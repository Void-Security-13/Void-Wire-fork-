using System;
using System.Diagnostics;
using System.IO;
using System.Net.Security;
using System.Net.Sockets;
using System.Text;

namespace VoidWire
{
    /// <summary>
    /// v2rayNG's "real delay", as in the Android app: generate_204 twice over one
    /// kept-alive connection, and the faster one counts.
    /// </summary>
    public static class Ping
    {
        public static long? Measure(int? proxyPort = null) =>
            Probe("www.gstatic.com", proxyPort) ?? Probe("www.google.com", proxyPort);

        private static long? Probe(string host, int? proxyPort)
        {
            long? best = null;
            try
            {
                var watch = Stopwatch.StartNew();
                using (var client = new TcpClient(AddressFamily.InterNetwork))
                {
                    if (!client.ConnectAsync(proxyPort == null ? host : "127.0.0.1", proxyPort ?? 443).Wait(6000)) return null;
                    client.ReceiveTimeout = client.SendTimeout = 6000;
                    if (proxyPort != null && !Connect(client.GetStream(), host)) return null;
                    using (var stream = new SslStream(client.GetStream()))
                    {
                        stream.AuthenticateAsClient(host);
                        var reader = new StreamReader(stream, Encoding.ASCII);
                        var request = Encoding.ASCII.GetBytes($"GET /generate_204 HTTP/1.1\r\nHost: {host}\r\n\r\n");
                        for (var i = 0; i < 2; i++)
                        {
                            stream.Write(request, 0, request.Length);
                            var status = reader.ReadLine();
                            if (status == null || !status.Contains(" 204")) break;
                            while (!string.IsNullOrEmpty(reader.ReadLine())) { }
                            var taken = watch.ElapsedMilliseconds;
                            best = Math.Min(best ?? long.MaxValue, taken);
                            watch.Restart();
                        }
                    }
                }
            }
            catch (Exception)
            {
                // A first answer still counts if the second request fails.
            }
            return best;
        }

        // Asks the local proxy for a way to the host.
        private static bool Connect(NetworkStream stream, string host)
        {
            var request = Encoding.ASCII.GetBytes($"CONNECT {host}:443 HTTP/1.1\r\nHost: {host}:443\r\n\r\n");
            stream.Write(request, 0, request.Length);
            var answer = new StringBuilder();
            while (!answer.ToString().EndsWith("\r\n\r\n"))
            {
                var next = stream.ReadByte();
                if (next < 0 || answer.Length > 4096) return false;
                answer.Append((char)next);
            }
            return answer.ToString().Contains(" 200 ");
        }
    }
}
