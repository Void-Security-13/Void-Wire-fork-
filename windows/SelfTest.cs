using System;
using System.IO;
using System.ServiceProcess;
using System.Threading;

namespace VoidWire
{
    /// <summary>Run by the build: brings a throwaway tunnel up and down again.</summary>
    public static class SelfTest
    {
        private class ProxyFailure : Exception
        {
            public ProxyFailure(string message, Exception inner = null) : base(message, inner) { }
        }

        /// <summary>Starts proxy mode, then sets the system proxy and puts it back.</summary>
        private static void TestProxy()
        {
            Proxy proxy = null;
            var settings = new Settings();
            try
            {
                proxy = Proxy.Start("selftest", "[Interface]\nPrivateKey = " + Keys.NewPrivate() + "\nAddress = 10.213.0.2/32\n" +
                    "[Peer]\nPublicKey = " + Keys.Public(Keys.NewPrivate()) + "\nAllowedIPs = 0.0.0.0/0\nEndpoint = 192.0.2.1:51820\n");
                proxy.Stats().GetAwaiter().GetResult();
                var before = SystemProxy.Read();
                SystemProxy.Set(settings, proxy.HttpPort, () => { });
                if (SystemProxy.Read().Server != "127.0.0.1:" + proxy.HttpPort) throw new ProxyFailure("The system proxy was not set");
                SystemProxy.Restore(settings, () => { });
                var after = SystemProxy.Read();
                if (after.Server != before.Server || after.Flags != before.Flags) throw new ProxyFailure("The system proxy was not restored");
                if (!proxy.Alive) throw new ProxyFailure("The proxy stopped");
            }
            catch (Exception e) when (!(e is ProxyFailure))
            {
                throw new ProxyFailure("Proxy mode failed: " + e.Message, e);
            }
            finally
            {
                SystemProxy.Restore(settings, () => { });
                proxy?.Stop();
            }
        }

        public static int Run()
        {
            var path = Path.Combine(Store.Folder, "selftest.conf");
            try
            {
                Store.Prepare();
                File.WriteAllText(path, "[Interface]\nPrivateKey = " + Keys.NewPrivate() + "\nAddress = 10.213.0.2/32\n" +
                    "[Peer]\nPublicKey = " + Keys.Public(Keys.NewPrivate()) + "\nAllowedIPs = 10.213.0.0/24\nEndpoint = 192.0.2.1:51820\n");
                Tunnel.Service.Add(path, true);
                using (var service = new ServiceController("WireGuardTunnel$selftest"))
                    service.WaitForStatus(ServiceControllerStatus.Running, TimeSpan.FromSeconds(40));
                Exception failure = null;
                for (var i = 0; i < 20; i++)
                {
                    Thread.Sleep(1000);
                    try
                    {
                        var peers = Tunnel.Service.GetAdapter(path).GetConfiguration().Peers.Length;
                        if (peers == 1) { TestProxy(); return 0; }
                    }
                    catch (Exception e) when (!(e is ProxyFailure)) { failure = e; }
                }
                throw failure ?? new InvalidOperationException("The adapter has no peer");
            }
            catch (Exception e)
            {
                File.WriteAllText("selftest.txt", e.ToString());
                return 1;
            }
            finally
            {
                try { Tunnel.Service.Remove(path, true); } catch (Exception) { }
                File.Delete(path);
            }
        }
    }
}
