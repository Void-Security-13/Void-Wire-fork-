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

            if (args.Length >= 1 && args[0] == "/selftest")
                return SelfTest.Run();
            // Started by an update: let the old copy leave first.
            if (args.Length >= 2 && args[0] == "/wait" && int.TryParse(args[1], out var old))
            {
                try { System.Diagnostics.Process.GetProcessById(old).WaitForExit(20000); }
                catch (ArgumentException) { }
            }

            using (new Mutex(true, "Global\\VoidWireApp", out var first))
            {
                if (!first) return 0;
                var app = new Application();
                app.Resources.MergedDictionaries.Add((ResourceDictionary)Application.LoadComponent(
                    new Uri("/VoidWire;component/Theme.xaml", UriKind.Relative)));
                // Closing the window keeps the program in the tray.
                app.ShutdownMode = ShutdownMode.OnExplicitShutdown;
                app.DispatcherUnhandledException += (s, e) =>
                {
                    MessageBox.Show(e.Exception.Message, "Void Wire");
                    e.Handled = true;
                };
                Updater.Clean();
                new MainWindow().Show();
                return app.Run();
            }
        }
    }
}
