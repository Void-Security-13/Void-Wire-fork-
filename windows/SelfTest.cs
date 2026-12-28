using System;
using System.IO;
using System.ServiceProcess;
using System.Threading;

namespace VoidWire
{
    /// <summary>Run by the build: brings a throwaway tunnel up and down again.</summary>
    public static class SelfTest
    {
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
                        if (peers == 1) return 0;
                    }
                    catch (Exception e) { failure = e; }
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
