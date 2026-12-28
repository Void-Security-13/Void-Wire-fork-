using System;
using System.ComponentModel;
using System.Runtime.InteropServices;

namespace VoidWire
{
    /// <summary>The Windows proxy settings as they were before Void Wire changed them.</summary>
    public class ProxyBackup
    {
        public int Flags { get; set; }
        public string Server { get; set; }
        public string Bypass { get; set; }
        public string Script { get; set; }
        /// <summary>What Void Wire put there.</summary>
        public string Ours { get; set; }
    }

    public static class SystemProxy
    {
        private const string Bypass = "localhost;127.*;10.*;172.16.*;172.17.*;172.18.*;172.19.*;172.20.*;172.21.*;172.22.*;" +
            "172.23.*;172.24.*;172.25.*;172.26.*;172.27.*;172.28.*;172.29.*;172.30.*;172.31.*;192.168.*;<local>";

        /// <summary>The caller saves <paramref name="settings"/>, so that a crash can be undone later.</summary>
        public static void Set(Settings settings, int port, Action save)
        {
            var server = "127.0.0.1:" + port;
            if (settings.ProxyBackup == null)
            {
                var now = Read();
                settings.ProxyBackup = now;
            }
            settings.ProxyBackup.Ours = server;
            save();
            Write(1 | 2, server, Bypass, "");
        }

        /// <summary>Puts the old settings back, unless someone else has changed them since.</summary>
        public static void Restore(Settings settings, Action save)
        {
            var old = settings.ProxyBackup;
            if (old == null) return;
            if (Read().Server == old.Ours) Write(old.Flags, old.Server ?? "", old.Bypass ?? "", old.Script ?? "");
            settings.ProxyBackup = null;
            save();
        }

        public static ProxyBackup Read()
        {
            var options = new[] { new Option { Id = 1 }, new Option { Id = 2 }, new Option { Id = 3 }, new Option { Id = 4 } };
            WithList(options, (ref OptionList list) =>
            {
                var size = Marshal.SizeOf(typeof(OptionList));
                if (!InternetQueryOption(IntPtr.Zero, 75, ref list, ref size)) throw new Win32Exception();
                var size1 = Marshal.SizeOf(typeof(Option));
                for (var i = 0; i < options.Length; i++)
                    options[i] = (Option)Marshal.PtrToStructure(list.Options + i * size1, typeof(Option));
            });
            string Take(IntPtr pointer)
            {
                if (pointer == IntPtr.Zero) return "";
                var text = Marshal.PtrToStringUni(pointer);
                Marshal.FreeHGlobal(pointer);
                return text;
            }
            return new ProxyBackup
            {
                Flags = (int)options[0].Value.ToInt64(), Server = Take(options[1].Value),
                Bypass = Take(options[2].Value), Script = Take(options[3].Value)
            };
        }

        private static void Write(int flags, string server, string bypass, string script)
        {
            var options = new[]
            {
                new Option { Id = 1, Value = (IntPtr)flags },
                new Option { Id = 2, Value = Marshal.StringToHGlobalUni(server) },
                new Option { Id = 3, Value = Marshal.StringToHGlobalUni(bypass) },
                new Option { Id = 4, Value = Marshal.StringToHGlobalUni(script) }
            };
            try
            {
                WithList(options, (ref OptionList list) =>
                {
                    if (!InternetSetOption(IntPtr.Zero, 75, ref list, Marshal.SizeOf(typeof(OptionList)))) throw new Win32Exception();
                });
                // Tell running programs.
                InternetSetOption(IntPtr.Zero, 39, IntPtr.Zero, 0);
                InternetSetOption(IntPtr.Zero, 37, IntPtr.Zero, 0);
            }
            finally
            {
                for (var i = 1; i < options.Length; i++) Marshal.FreeHGlobal(options[i].Value);
            }
        }

        private delegate void ListAction(ref OptionList list);

        private static void WithList(Option[] options, ListAction action)
        {
            var size = Marshal.SizeOf(typeof(Option));
            var memory = Marshal.AllocHGlobal(size * options.Length);
            try
            {
                for (var i = 0; i < options.Length; i++) Marshal.StructureToPtr(options[i], memory + i * size, false);
                var list = new OptionList { Size = Marshal.SizeOf(typeof(OptionList)), Count = options.Length, Options = memory };
                action(ref list);
            }
            finally
            {
                Marshal.FreeHGlobal(memory);
            }
        }

        [StructLayout(LayoutKind.Sequential)]
        private struct Option
        {
            public int Id;
            public IntPtr Value;
        }

        [StructLayout(LayoutKind.Sequential)]
        private struct OptionList
        {
            public int Size;
            public IntPtr Connection;
            public int Count;
            public int Error;
            public IntPtr Options;
        }

        [DllImport("wininet.dll", CharSet = CharSet.Unicode, SetLastError = true)]
        private static extern bool InternetQueryOption(IntPtr internet, int option, ref OptionList list, ref int size);
        [DllImport("wininet.dll", CharSet = CharSet.Unicode, SetLastError = true)]
        private static extern bool InternetSetOption(IntPtr internet, int option, ref OptionList list, int size);
        [DllImport("wininet.dll", SetLastError = true)]
        private static extern bool InternetSetOption(IntPtr internet, int option, IntPtr buffer, int size);
    }
}
