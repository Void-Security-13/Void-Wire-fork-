using System;
using System.Diagnostics;
using System.IO;
using System.IO.Compression;
using System.Net.Http;
using System.Reflection;
using System.Text.RegularExpressions;
using System.Threading.Tasks;

namespace VoidWire
{
    /// <summary>Installs a newer release from GitHub over the running program.</summary>
    public static class Updater
    {
        private const string Latest = "https://api.github.com/repos/Void-Security-13/Void-Wire-fork-/releases/latest";
        private const string Asset = "VoidWireWindows.zip";
        private static readonly HttpClient Http = new HttpClient { Timeout = TimeSpan.FromMinutes(5) };

        public static Version Current => Assembly.GetExecutingAssembly().GetName().Version;
        private static string Home => Path.GetDirectoryName(Assembly.GetExecutingAssembly().Location);

        /// <summary>The download link of a newer build, or null.</summary>
        public static async Task<string> Check()
        {
            var request = new HttpRequestMessage(HttpMethod.Get, Latest);
            request.Headers.TryAddWithoutValidation("User-Agent", "VoidWire");
            using (var response = await Http.SendAsync(request))
            {
                response.EnsureSuccessStatusCode();
                var body = await response.Content.ReadAsStringAsync();
                // Releases are tagged "build-<1000 + build number>".
                var tag = Regex.Match(body, "\"tag_name\"\\s*:\\s*\"build-(\\d+)\"");
                var link = Regex.Match(body, "\"browser_download_url\"\\s*:\\s*\"([^\"]*/" + Regex.Escape(Asset) + ")\"");
                if (!tag.Success || !link.Success) return null;
                return int.Parse(tag.Groups[1].Value) - 1000 > Current.Build ? link.Groups[1].Value : null;
            }
        }

        /// <summary>Replaces the program's files; the caller then starts it again.</summary>
        public static async Task Install(string link)
        {
            var bytes = await Http.GetByteArrayAsync(link);
            using (var zip = new ZipArchive(new MemoryStream(bytes)))
            {
                foreach (var entry in zip.Entries)
                {
                    if (entry.Name.Length == 0) continue;
                    var target = Path.Combine(Home, entry.Name);
                    // Windows lets a file in use be renamed, though not overwritten.
                    if (File.Exists(target))
                    {
                        File.Delete(target + ".old");
                        File.Move(target, target + ".old");
                    }
                    entry.ExtractToFile(target);
                }
            }
        }

        public static void Clean()
        {
            foreach (var file in Directory.GetFiles(Home, "*.old"))
            {
                try { File.Delete(file); }
                catch (IOException) { }
                catch (UnauthorizedAccessException) { }
            }
        }

        public static void Restart() =>
            Process.Start(Path.Combine(Home, "VoidWire.exe"), "/wait " + Process.GetCurrentProcess().Id);
    }
}
