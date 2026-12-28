using System;
using System.Collections.Concurrent;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Net;
using System.Net.Http;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Runtime.InteropServices;
using System.Text;
using System.Threading;
using System.Threading.Tasks;

namespace VoidWire
{
    /// <summary>
    /// Proxy mode: wireproxy runs the config in user space and offers it as a local
    /// HTTP and SOCKS5 proxy, so no network adapter is made.
    /// </summary>
    public class Proxy
    {
        public static readonly ConcurrentQueue<string> Lines = new ConcurrentQueue<string>();
        private static readonly HttpClient Local = new HttpClient(new HttpClientHandler { UseProxy = false }) { Timeout = TimeSpan.FromSeconds(1) };
        private static IntPtr job;
        private Process process;
        private int info;

        public string Name { get; private set; }
        public int HttpPort { get; private set; }
        public int SocksPort { get; private set; }
        public bool Alive => !process.HasExited;

        public static Proxy Start(string name, string config)
        {
            var program = Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "wireproxy.exe");
            if (!File.Exists(program)) throw new FileNotFoundException("wireproxy.exe is missing. Extract the whole zip again.");
            var proxy = new Proxy { Name = name, SocksPort = FreePort(10808) };
            proxy.HttpPort = FreePort(10809);
            proxy.info = FreePort(0);
            var path = Path.Combine(Store.Folder, "proxy.conf");
            File.WriteAllText(path, Build(config, proxy.HttpPort, proxy.SocksPort));
            try
            {
                proxy.process = new Process
                {
                    StartInfo = new ProcessStartInfo(program, $"-c \"{path}\" -i 127.0.0.1:{proxy.info}")
                    {
                        UseShellExecute = false, CreateNoWindow = true, RedirectStandardError = true, RedirectStandardOutput = true
                    }
                };
                var errors = new ConcurrentQueue<string>();
                DataReceivedEventHandler read = (s, e) =>
                {
                    if (e.Data == null) return;
                    Lines.Enqueue("[proxy] " + e.Data);
                    errors.Enqueue(e.Data);
                    while (errors.Count > 4) errors.TryDequeue(out _);
                    while (Lines.Count > 500) Lines.TryDequeue(out _);
                };
                proxy.process.ErrorDataReceived += read;
                proxy.process.OutputDataReceived += read;
                proxy.process.Start();
                KillWithUs(proxy.process);
                proxy.process.BeginErrorReadLine();
                proxy.process.BeginOutputReadLine();
                var watch = Stopwatch.StartNew();
                while (!Listening(proxy.HttpPort) || !Listening(proxy.SocksPort))
                {
                    if (proxy.process.HasExited || watch.ElapsedMilliseconds > 15000)
                    {
                        proxy.Stop();
                        throw new InvalidOperationException("The proxy did not start.\n" + string.Join("\n", errors));
                    }
                    Thread.Sleep(100);
                }
                return proxy;
            }
            finally
            {
                // It holds the private key and has been read by now.
                File.Delete(path);
            }
        }

        public void Stop()
        {
            try
            {
                if (!process.HasExited) process.Kill();
                process.WaitForExit(5000);
            }
            catch (InvalidOperationException) { }
            catch (System.ComponentModel.Win32Exception) { }
        }

        /// <summary>Traffic and last handshake, as WireGuard reports them.</summary>
        public async Task<Tuple<ulong, ulong, DateTime>> Stats()
        {
            ulong rx = 0, tx = 0;
            long seconds = 0;
            foreach (var line in (await Local.GetStringAsync($"http://127.0.0.1:{info}/metrics")).Split('\n'))
            {
                var pair = line.Trim().Split('=');
                if (pair.Length != 2) continue;
                if (pair[0] == "rx_bytes" && ulong.TryParse(pair[1], out var r)) rx += r;
                if (pair[0] == "tx_bytes" && ulong.TryParse(pair[1], out var t)) tx += t;
                if (pair[0] == "last_handshake_time_sec" && long.TryParse(pair[1], out var h)) seconds = Math.Max(seconds, h);
            }
            return Tuple.Create(rx, tx, seconds == 0 ? DateTime.MinValue : DateTimeOffset.FromUnixTimeSeconds(seconds).UtcDateTime);
        }

        // Only the keys WireGuard knows are passed on: a config must not open other ports.
        private static string Build(string config, int http, int socks)
        {
            var allowed = new Dictionary<string, string[]>(StringComparer.OrdinalIgnoreCase)
            {
                ["Interface"] = new[] { "PrivateKey", "Address", "DNS", "MTU", "ListenPort" },
                ["Peer"] = new[] { "PublicKey", "PresharedKey", "Endpoint", "AllowedIPs", "PersistentKeepalive" }
            };
            var sections = new List<Tuple<string, Dictionary<string, List<string>>>>();
            foreach (var raw in config.Split('\n'))
            {
                var line = raw.Split('#')[0].Trim();
                if (line.StartsWith("["))
                {
                    sections.Add(Tuple.Create(line.Trim('[', ']').Trim(), new Dictionary<string, List<string>>(StringComparer.OrdinalIgnoreCase)));
                    continue;
                }
                var pair = line.Split(new[] { '=' }, 2);
                if (pair.Length != 2 || sections.Count == 0 || !allowed.TryGetValue(sections.Last().Item1, out var keys)) continue;
                var key = keys.FirstOrDefault(k => k.Equals(pair[0].Trim(), StringComparison.OrdinalIgnoreCase));
                if (key == null) continue;
                if (!sections.Last().Item2.TryGetValue(key, out var values)) sections.Last().Item2[key] = values = new List<string>();
                values.Add(pair[1].Trim());
            }
            var result = new StringBuilder();
            foreach (var section in sections.Where(s => allowed.ContainsKey(s.Item1)))
            {
                if (section.Item1.Equals("Interface", StringComparison.OrdinalIgnoreCase))
                {
                    // Search domains are not addresses, and names need some server.
                    section.Item2.TryGetValue("DNS", out var dns);
                    var servers = string.Join(",", dns ?? new List<string>()).Split(',').Select(s => s.Trim())
                        .Where(s => IPAddress.TryParse(s, out _)).ToList();
                    section.Item2["DNS"] = servers.Count > 0 ? servers : new List<string> { "1.1.1.1" };
                }
                result.Append('[').Append(section.Item1).Append("]\n");
                foreach (var item in section.Item2) result.Append(item.Key).Append(" = ").Append(string.Join(", ", item.Value)).Append('\n');
            }
            return result.Append($"[Socks5]\nBindAddress = 127.0.0.1:{socks}\n[http]\nBindAddress = 127.0.0.1:{http}\n").ToString();
        }

        private static bool Listening(int port) =>
            IPGlobalProperties.GetIPGlobalProperties().GetActiveTcpListeners().Any(e => e.Port == port);

        private static int FreePort(int wanted)
        {
            if (wanted != 0 && !Listening(wanted)) return wanted;
            var listener = new TcpListener(IPAddress.Loopback, 0);
            listener.Start();
            var port = ((IPEndPoint)listener.LocalEndpoint).Port;
            listener.Stop();
            return port;
        }

        // A job object ends wireproxy even if this program crashes.
        private static void KillWithUs(Process child)
        {
            if (job == IntPtr.Zero)
            {
                job = CreateJobObject(IntPtr.Zero, null);
                var limits = new ExtendedLimits();
                limits.Basic.LimitFlags = 0x2000; // KILL_ON_JOB_CLOSE
                SetInformationJobObject(job, 9, ref limits, Marshal.SizeOf(typeof(ExtendedLimits)));
            }
            AssignProcessToJobObject(job, child.Handle);
        }

        [StructLayout(LayoutKind.Sequential)]
        private struct BasicLimits
        {
            public long PerProcessUserTime, PerJobUserTime;
            public uint LimitFlags;
            public UIntPtr MinimumWorkingSet, MaximumWorkingSet;
            public uint ActiveProcessLimit;
            public UIntPtr Affinity;
            public uint PriorityClass, SchedulingClass;
        }

        [StructLayout(LayoutKind.Sequential)]
        private struct ExtendedLimits
        {
            public BasicLimits Basic;
            public ulong Read, Write, Other, ReadBytes, WriteBytes, OtherBytes;
            public UIntPtr ProcessMemory, JobMemory, PeakProcessMemory, PeakJobMemory;
        }

        [DllImport("kernel32.dll", CharSet = CharSet.Unicode)]
        private static extern IntPtr CreateJobObject(IntPtr security, string name);
        [DllImport("kernel32.dll")]
        private static extern bool SetInformationJobObject(IntPtr job, int type, ref ExtendedLimits limits, int length);
        [DllImport("kernel32.dll")]
        private static extern bool AssignProcessToJobObject(IntPtr job, IntPtr process);
    }
}
