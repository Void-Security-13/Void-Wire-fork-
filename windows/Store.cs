using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Net.Http;
using System.Security.AccessControl;
using System.Security.Principal;
using System.Text;
using System.Threading.Tasks;
using System.Web.Script.Serialization;

namespace VoidWire
{
    public class Entry
    {
        public string Name { get; set; }
        public string Config { get; set; }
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
        public List<Subscription> Subscriptions { get; set; } = new List<Subscription>();
        public string Language { get; set; } = "fa";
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
                if (entries.Count == 0) throw new InvalidDataException("No WireGuard config in this link");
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

        private static List<Entry> Parse(string body)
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
