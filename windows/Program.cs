using System;
using System.Threading;
using System.Windows;

namespace VoidWire
{
    public static class Program
    {
        [STAThread]
        public static int Main(string[] args)
        {
            // Windows starts this same program as the tunnel service.
            if (args.Length >= 2 && args[0] == "/service")
                return Tunnel.Service.Run(args[1]) ? 0 : 1;

            using (new Mutex(true, "Global\\VoidWireApp", out var first))
            {
                if (!first) return 0;
                var app = new Application();
                app.DispatcherUnhandledException += (s, e) =>
                {
                    MessageBox.Show(e.Exception.Message, "Void Wire");
                    e.Handled = true;
                };
                return app.Run(new MainWindow());
            }
        }
    }
}
