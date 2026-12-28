using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Net.Http;
using System.Security.AccessControl;
using System.Security.Principal;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading.Tasks;
using System.Web.Script.Serialization;

namespace VoidWire
{
    public class Entry
    {
        public string Name { get; set; }
        public string Config { get; set; }
    }

    /// <summary>One row of the tunnel list.</summary>
    public class TunnelInfo
    {
        public string Name { get; set; }
        public string Config { get; set; }
        /// <summary>Link whose figures it shows, or null.</summary>
        public string Url { get; set; }
        /// <summary>Made by that link, so an update of the link may replace it.</summary>
        public bool FromLink { get; set; }
    }

    public class Subscription
    {
        public string Url { get; set; }
        public List<Entry> Entries { get; set; } = new List<Entry>();
        public long Used { get; set; }
        public long Total { get; set; }
        public long Expire { get; set; }
        public bool HasUsage { get; set; }
    }

    public class Settings
    {
        public List<TunnelInfo> Tunnels { get; set; } = new List<TunnelInfo>();
        public List<Subscription> Subscriptions { get; set; } = new List<Subscription>();
        public string Language { get; set; } = "en";
        /// <summary>"tun": all traffic through a network adapter. "proxy": only programs that use the system proxy.</summary>
        public string Mode { get; set; } = "tun";
        /// <summary>Set while the system proxy points at Void Wire.</summary>
        public ProxyBackup ProxyBackup { get; set; }

        public Subscription Link(string url) => Subscriptions.FirstOrDefault(s => s.Url == url);

        public string FreeName(string wanted)
        {
            var name = Regex.Replace(wanted ?? "", "[^a-zA-Z0-9_=+.-]+", "-").Trim('-', '.');
            if (name.Length > 15) name = name.Substring(0, 15).Trim('-', '.');
            if (name.Length == 0) name = "VoidWire";
            var result = name;
            for (var i = 2; Tunnels.Any(t => string.Equals(t.Name, result, StringComparison.OrdinalIgnoreCase)); i++)
                result = name.Substring(0, Math.Min(name.Length, 15 - ("-" + i).Length)) + "-" + i;
            return result;
        }

        public static string PrivateKey(string config) =>
            Regex.Match(config, @"(?im)^\s*PrivateKey\s*=\s*(\S+)").Groups[1].Value;

        /// <summary>Makes the list match what the link now holds. Configs added by hand stay.</summary>
        public void Apply(Subscription link)
        {
            var old = Tunnels.Where(t => t.Url == link.Url && t.FromLink).ToList();
            foreach (var entry in link.Entries)
            {
                var key = PrivateKey(entry.Config);
                var same = old.FirstOrDefault(t => PrivateKey(t.Config) == key)
                    ?? Tunnels.FirstOrDefault(t => !t.FromLink && PrivateKey(t.Config) == key);
                if (same == null)
                    Tunnels.Add(new TunnelInfo { Name = FreeName(entry.Name), Config = entry.Config, Url = link.Url, FromLink = true });
                else
                {
                    old.Remove(same);
                    same.Url = link.Url;
                    if (same.FromLink) same.Config = entry.Config;
                }
            }
            if (link.Entries.Count > 0)
                foreach (var gone in old) Tunnels.Remove(gone);
        }

        /// <summary>A link with no config left goes with the deleted one.</summary>
        public void Delete(TunnelInfo tunnel)
        {
            Tunnels.Remove(tunnel);
            Subscriptions.RemoveAll(s => Tunnels.All(t => t.Url != s.Url));
        }
    }

    /// <summary>Saved links and their configs. The folder holds private keys.</summary>
    public static class Store
    {
        public static readonly string Folder = Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.CommonApplicationData), "VoidWire");
        private static string FilePath => Path.Combine(Folder, "settings.json");
        private static readonly HttpClient Http = new HttpClient { Timeout = TimeSpan.FromSeconds(20), MaxResponseContentBufferSize = 512 * 1024 };

        /// <summary>Only the system and administrators may read what is kept here.</summary>
        public static void Prepare()
        {
            Directory.CreateDirectory(Folder);
            var security = new DirectorySecurity();
            security.SetAccessRuleProtection(true, false);
            foreach (var who in new[] { WellKnownSidType.LocalSystemSid, WellKnownSidType.BuiltinAdministratorsSid })
                security.AddAccessRule(new FileSystemAccessRule(new SecurityIdentifier(who, null), FileSystemRights.FullControl,
                    InheritanceFlags.ContainerInherit | InheritanceFlags.ObjectInherit, PropagationFlags.None, AccessControlType.Allow));
            Directory.SetAccessControl(Folder, security);
        }

        public static Settings Load()
        {
            try
            {
                return new JavaScriptSerializer().Deserialize<Settings>(File.ReadAllText(FilePath)) ?? new Settings();
            }
            catch (FileNotFoundException)
            {
                return new Settings();
            }
        }

        public static void Save(Settings settings) =>
            File.WriteAllText(FilePath, new JavaScriptSerializer().Serialize(settings));

        /// <summary>Reads figures, and unless <paramref name="usageOnly"/> the configs too.</summary>
        public static async Task Update(Subscription subscription, bool usageOnly)
        {
            var request = new HttpRequestMessage(HttpMethod.Get, subscription.Url);
            request.Headers.TryAddWithoutValidation("User-Agent", "VoidWire");
            using (var response = await Http.SendAsync(request))
            {
                response.EnsureSuccessStatusCode();
                if (response.Headers.TryGetValues("Subscription-Userinfo", out var header))
                    ReadUsage(subscription, header.First());
                if (usageOnly) return;
                var entries = Parse(await response.Content.ReadAsStringAsync());
                if (entries.Count == 0 && !subscription.HasUsage) throw new InvalidDataException("No WireGuard config in this link");
                subscription.Entries = entries;
            }
        }

        private static void ReadUsage(Subscription subscription, string header)
        {
            var values = new Dictionary<string, long>(StringComparer.OrdinalIgnoreCase);
            foreach (var part in header.Split(';'))
            {
                var pair = part.Split('=');
                if (pair.Length == 2 && long.TryParse(pair[1].Trim(), out var number)) values[pair[0].Trim()] = number;
            }
            values.TryGetValue("upload", out var up);
            values.TryGetValue("download", out var down);
            values.TryGetValue("total", out var total);
            values.TryGetValue("expire", out var expire);
            subscription.Used = up + down;
            subscription.Total = total;
            subscription.Expire = expire;
            subscription.HasUsage = true;
        }

        public static List<Entry> Parse(string body)
        {
            if (!body.Contains("://"))
            {
                var text = body.Trim().Replace('-', '+').Replace('_', '/');
                text = text.PadRight(text.Length + (4 - text.Length % 4) % 4, '=');
                try { body = Encoding.UTF8.GetString(Convert.FromBase64String(text)); }
                catch (FormatException) { }
            }
            return body.Split('\n').Select(l => l.Trim()).Where(l => l.StartsWith("wireguard://"))
                .Select(ParseLink).Where(e => e != null).ToList();
        }

        // Values come from the network: never let one start a new config line.
        private static string Clean(string value) => value.Replace("\r", "").Replace("\n", "").Trim();

        private static Entry ParseLink(string link)
        {
            var rest = link.Substring("wireguard://".Length);
            var hash = rest.IndexOf('#');
            var remark = hash < 0 ? "" : Uri.UnescapeDataString(rest.Substring(hash + 1));
            if (hash >= 0) rest = rest.Substring(0, hash);
            var parts = rest.Split(new[] { '?' }, 2);
            var authority = parts[0].TrimEnd('/');
            var at = authority.LastIndexOf('@');
            var query = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
            foreach (var item in (parts.Length > 1 ? parts[1] : "").Split('&'))
            {
                var pair = item.Split(new[] { '=' }, 2);
                if (pair.Length == 2) query[pair[0]] = Clean(Uri.UnescapeDataString(pair[1].Replace('+', ' ')));
            }
            if (at < 0 || !query.TryGetValue("publickey", out var publicKey) || !query.TryGetValue("address", out var address))
                return null;
            string Get(string key, string fallback) => query.TryGetValue(key, out var v) && v.Length > 0 ? v : fallback;
            var config = "[Interface]\n" +
                $"PrivateKey = {Clean(Uri.UnescapeDataString(authority.Substring(0, at)))}\n" +
                $"Address = {address}\nDNS = {Get("dns", "1.1.1.1")}\nMTU = {Get("mtu", "1280")}\n" +
                $"[Peer]\nPublicKey = {publicKey}\n" +
                (query.TryGetValue("presharedkey", out var psk) ? $"PresharedKey = {psk}\n" : "") +
                $"AllowedIPs = 0.0.0.0/0, ::/0\nEndpoint = {Clean(authority.Substring(at + 1))}\n" +
                $"PersistentKeepalive = {Get("keepalive", "25")}\n";
            return new Entry { Name = remark.Length > 0 ? remark : "Void Wire", Config = config };
        }
    }
}
