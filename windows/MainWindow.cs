using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.IO.Compression;
using System.Linq;
using System.ServiceProcess;
using System.Text.RegularExpressions;
using System.Threading.Tasks;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;
using System.Windows.Media.Animation;
using System.Windows.Media.Imaging;
using System.Windows.Shapes;
using System.Windows.Threading;
using Forms = System.Windows.Forms;
using Path = System.IO.Path;

namespace VoidWire
{
    /// <summary>Remaining share of the plan: starts full and empties.</summary>
    public class UsageRing : FrameworkElement
    {
        public double Fraction;

        protected override void OnRender(DrawingContext dc)
        {
            var center = new Point(ActualWidth / 2, ActualHeight / 2);
            var radius = Math.Min(center.X, center.Y) - 5;
            dc.DrawEllipse(null, new Pen(MainWindow.Brush("#2A0A0A"), 7), center, radius, radius);
            var pen = new Pen(MainWindow.Brush("#FF1414"), 7);
            if (Fraction >= 1) { dc.DrawEllipse(null, pen, center, radius, radius); return; }
            if (Fraction <= 0) return;
            // Any use at all leaves a gap that can be seen.
            var angle = Math.Min(Fraction * 360, 350) * Math.PI / 180;
            var geometry = new StreamGeometry();
            using (var g = geometry.Open())
            {
                g.BeginFigure(new Point(center.X, center.Y - radius), false, false);
                g.ArcTo(new Point(center.X + radius * Math.Sin(angle), center.Y - radius * Math.Cos(angle)),
                    new Size(radius, radius), 0, angle > Math.PI, SweepDirection.Clockwise, true, false);
            }
            dc.DrawGeometry(null, pen, geometry);
        }
    }

    public class MainWindow : Window
    {
        private const string Telegram = "https://t.me/VoidSecurity13";
        private readonly Settings settings;
        private readonly ImageSource logo = new BitmapImage(new Uri("pack://application:,,,/dragon.png"));
        private readonly Forms.NotifyIcon tray = new Forms.NotifyIcon();
        private ListBox list;
        private StackPanel details;
        private TextBox log;
        private UsageRing ring;
        private TextBlock dataLeft, daysLeft, used;
        private Button linkButton, activate, connect;
        private TextBlock proxyInfo;
        private RadioButton tunChoice, proxyChoice;
        private Proxy proxy;
        private TextBlock state, rxTx, handshake;
        private string active;
        private bool busy, quitting;
        private uint logCursor = Tunnel.Ringlogger.CursorAll;
        private Tunnel.Ringlogger ringlog;
        private DateTime lastFetch;
        private long lastBytes = -1, pending;
        private readonly Dictionary<TunnelInfo, Tuple<string, string>> pings = new Dictionary<TunnelInfo, Tuple<string, string>>();
        private readonly HashSet<string> warned = new HashSet<string>();
        private string shownLink, newer;
        private bool pinging;
        private StackPanel subscriptions;
        private int tab;

        public static SolidColorBrush Brush(string color) => new SolidColorBrush((Color)ColorConverter.ConvertFromString(color));

        private bool Persian => settings.Language == "fa";
        private string T(string fa, string en) => Persian ? fa : en;
        private TunnelInfo Selected => (list?.SelectedItem as ListBoxItem)?.Tag as TunnelInfo;

        private static string ConfigPath(string name) => Path.Combine(Store.Folder, name + ".conf");
        private static string ServiceName(string name) => "WireGuardTunnel$" + name;

        public MainWindow()
        {
            Store.Prepare();
            settings = Store.Load();
            // Left over if the program or Windows stopped while in proxy mode.
            ClearSystemProxy();
            Application.Current.SessionEnding += (s, e) => StopProxy();
            Application.Current.Exit += (s, e) => StopProxy();
            // The first test build kept only links: fetch their configs again.
            if (settings.Tunnels.Count == 0) foreach (var link in settings.Subscriptions) settings.Apply(link);
            Title = "Void Wire";
            Width = 820;
            Height = 620;
            MinWidth = 700;
            MinHeight = 500;
            Background = Brush("#0B0607");
            Foreground = Brushes.White;
            Icon = logo;
            FontFamily = new FontFamily("Segoe UI");
            Build(settings.Tunnels.FirstOrDefault()?.Name);

            tray.Icon = System.Drawing.Icon.ExtractAssociatedIcon(Process.GetCurrentProcess().MainModule.FileName);
            tray.Text = "Void Wire";
            tray.Visible = true;
            tray.ContextMenuStrip = new Forms.ContextMenuStrip();
            tray.ContextMenuStrip.Opening += (s, e) => { BuildTrayMenu(); e.Cancel = false; };
            tray.DoubleClick += (s, e) => Restore();
            BuildTrayMenu();

            var timer = new DispatcherTimer { Interval = TimeSpan.FromSeconds(1) };
            timer.Tick += async (s, e) => await Tick();
            timer.Start();
            Loaded += async (s, e) =>
            {
                await UpdateLinks(false);
                await CheckUpdate(false);
            };
            // Config files can be dropped on the window.
            AllowDrop = true;
            Drop += (s, e) =>
            {
                if (e.Data.GetData(DataFormats.FileDrop) is string[] files) ImportFiles(files);
            };
            InputBindings.Add(new KeyBinding(new Command(ImportClipboard), Key.V, ModifierKeys.Control));
            InputBindings.Add(new KeyBinding(new Command(() => ImportFiles()), Key.O, ModifierKeys.Control));
            InputBindings.Add(new KeyBinding(new Command(AddEmpty), Key.N, ModifierKeys.Control));
        }

        private class Command : ICommand
        {
            private readonly Action action;
            public Command(Action action) => this.action = action;
            public event EventHandler CanExecuteChanged { add { } remove { } }
            public bool CanExecute(object parameter) => true;
            public void Execute(object parameter) => action();
        }

        protected override void OnClosing(System.ComponentModel.CancelEventArgs e)
        {
            if (!quitting)
            {
                e.Cancel = true;
                Hide();
            }
            base.OnClosing(e);
        }

        private void Restore()
        {
            Show();
            WindowState = WindowState.Normal;
            Activate();
        }

        private void BuildTrayMenu()
        {
            var menu = tray.ContextMenuStrip.Items;
            menu.Clear();
            menu.Add(active == null ? T("وضعیت: غیرفعال", "Status: Inactive") : T("وضعیت: فعال ", "Status: Active ") + active).Enabled = false;
            menu.Add(new Forms.ToolStripSeparator());
            foreach (var tunnel in settings.Tunnels)
            {
                var item = new Forms.ToolStripMenuItem(tunnel.Name) { Checked = tunnel.Name == active };
                item.Click += async (s, e) => await Toggle(tunnel);
                menu.Add(item);
            }
            menu.Add(new Forms.ToolStripSeparator());
            foreach (var mode in new[] { "tun", "proxy" })
            {
                var item = new Forms.ToolStripMenuItem(mode == "tun" ? "TUN" : "Proxy") { Checked = settings.Mode == mode };
                item.Click += async (s, e) => await SetMode(mode);
                menu.Add(item);
            }
            menu.Add(new Forms.ToolStripSeparator());
            menu.Add(T("باز کردن Void Wire", "Manage tunnels…"), null, (s, e) => Restore());
            menu.Add(T("خروج", "Exit"), null, async (s, e) => await Quit());
        }

        private async Task Quit()
        {
            if (active != null) await Deactivate();
            quitting = true;
            tray.Visible = false;
            tray.Dispose();
            Application.Current.Shutdown();
        }

        private static TextBlock Text(string text, double size = 13, Brush color = null) => new TextBlock
        {
            Text = text, FontSize = size, Foreground = color ?? Brushes.White, TextWrapping = TextWrapping.Wrap
        };

        private static Button Btn(string text, Action click, string tip = null)
        {
            var button = new Button { Content = text, Margin = new Thickness(0, 0, 6, 0), ToolTip = tip };
            button.Click += (s, e) => click();
            return button;
        }

        private void Build(string select)
        {
            FlowDirection = Persian ? FlowDirection.RightToLeft : FlowDirection.LeftToRight;
            var root = new DockPanel { Margin = new Thickness(8) };

            var footer = new DockPanel { Margin = new Thickness(0, 8, 0, 0) };
            var team = Text(T("ساخته شده توسط تیم VoidSecurity13@", "Made by the VoidSecurity13@ team"), 12, Brush("#FF5A3C"));
            team.Cursor = Cursors.Hand;
            team.VerticalAlignment = VerticalAlignment.Center;
            team.MouseLeftButtonUp += (s, e) => Process.Start(new ProcessStartInfo(Telegram) { UseShellExecute = true });
            footer.Children.Add(team);
            DockPanel.SetDock(footer, Dock.Bottom);
            root.Children.Add(footer);

            // Connect button and mode, as in v2rayN.
            var control = new WrapPanel { Margin = new Thickness(0, 8, 0, 0) };
            connect = Btn("", async () =>
            {
                if (pinging) return;
                if (active != null) await Deactivate();
                else if (Selected != null) await Toggle(Selected);
            });
            connect.FontSize = 16;
            connect.FontWeight = FontWeights.Bold;
            connect.MinWidth = 160;
            connect.Padding = new Thickness(16, 7, 16, 7);
            connect.Margin = new Thickness(0, 0, 14, 0);
            control.Children.Add(connect);
            foreach (var mode in new[] { "tun", "proxy" })
            {
                var choice = new RadioButton
                {
                    Content = mode == "tun" ? "TUN" : "Proxy", GroupName = "mode", IsChecked = settings.Mode == mode, Foreground = Brushes.White,
                    VerticalAlignment = VerticalAlignment.Center, VerticalContentAlignment = VerticalAlignment.Center,
                    Margin = new Thickness(0, 0, 14, 0),
                    ToolTip = mode == "tun" ? T("همه ترافیک کامپیوتر از تانل می‌رود", "All of the computer's traffic uses the tunnel")
                        : T("فقط برنامه‌هایی که از پروکسی ویندوز استفاده می‌کنند، مثل مرورگر", "Only programs that use the Windows proxy, such as browsers")
                };
                choice.Click += async (s, e) => await SetMode(mode);
                control.Children.Add(choice);
                if (mode == "tun") tunChoice = choice;
                else proxyChoice = choice;
            }
            proxyInfo = Text("", 12, Brush("#B9A9AB"));
            proxyInfo.VerticalAlignment = VerticalAlignment.Center;
            proxyInfo.FlowDirection = FlowDirection.LeftToRight;
            control.Children.Add(proxyInfo);
            DockPanel.SetDock(control, Dock.Bottom);
            root.Children.Add(control);

            var tabs = new TabControl();
            var page = new Grid { Margin = new Thickness(6) };
            page.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(250) });
            page.ColumnDefinitions.Add(new ColumnDefinition());

            var side = new DockPanel { Margin = new Thickness(0, 0, 8, 0) };
            var bar = new WrapPanel { Margin = new Thickness(0, 6, 0, 0) };
            var add = Btn(T("افزودن تانل ▾", "Add Tunnel ▾"), () => { });
            add.Click += (s, e) => ShowAddMenu(add);
            bar.Children.Add(add);
            bar.Children.Add(Btn("✕", async () => await DeleteSelected(), T("حذف تانل", "Remove selected tunnel")));
            bar.Children.Add(Btn("⇩", Export, T("خروجی همه تانل‌ها", "Export all tunnels to zip")));
            DockPanel.SetDock(bar, Dock.Bottom);
            side.Children.Add(bar);
            list = new ListBox();
            list.SelectionChanged += (s, e) => ShowDetails();
            list.MouseDoubleClick += async (s, e) => { if (Selected != null && !pinging) await Toggle(Selected); };
            list.KeyDown += async (s, e) => { if (e.Key == Key.Delete) await DeleteSelected(); };
            side.Children.Add(list);
            page.Children.Add(side);

            details = new StackPanel { Margin = new Thickness(0, 0, 6, 0) };
            var scroll = new ScrollViewer { Content = details, VerticalScrollBarVisibility = ScrollBarVisibility.Auto };
            Grid.SetColumn(scroll, 1);
            page.Children.Add(scroll);
            tabs.Items.Add(new TabItem { Header = T("تانل‌ها", "Tunnels"), Content = page });

            var logPage = new DockPanel { Margin = new Thickness(6) };
            var save = Btn(T("ذخیره", "Save"), SaveLog);
            save.HorizontalAlignment = HorizontalAlignment.Right;
            save.Margin = new Thickness(0, 6, 0, 0);
            DockPanel.SetDock(save, Dock.Bottom);
            logPage.Children.Add(save);
            log = new TextBox
            {
                IsReadOnly = true, FontFamily = new FontFamily("Consolas"), FlowDirection = FlowDirection.LeftToRight,
                VerticalScrollBarVisibility = ScrollBarVisibility.Auto, TextWrapping = TextWrapping.Wrap
            };
            logCursor = Tunnel.Ringlogger.CursorAll;
            logPage.Children.Add(log);
            tabs.Items.Add(new TabItem { Header = T("گزارش", "Log"), Content = logPage });

            subscriptions = new StackPanel { Margin = new Thickness(10) };
            tabs.Items.Add(new TabItem
            {
                Header = T("اشتراک‌ها", "Subscriptions"),
                Content = new ScrollViewer { Content = subscriptions, VerticalScrollBarVisibility = ScrollBarVisibility.Auto }
            });
            tabs.Items.Add(new TabItem { Header = T("تنظیمات", "Settings"), Content = SettingsPage() });
            tabs.SelectedIndex = tab;
            tabs.SelectionChanged += (s, e) => { if (e.Source == tabs) tab = tabs.SelectedIndex; };

            root.Children.Add(tabs);
            Content = root;
            ShowList(select);
            ShowState();
        }

        private void ShowList(string select)
        {
            list.Items.Clear();
            foreach (var tunnel in settings.Tunnels)
            {
                var row = new DockPanel { Width = 222 };
                row.Children.Add(new Ellipse
                {
                    Width = 10, Height = 10, Margin = new Thickness(0, 0, 8, 0), VerticalAlignment = VerticalAlignment.Center,
                    Fill = Brush(tunnel.Name == active ? "#35D07F" : "#555555")
                });
                var ping = Btn("Ping", async () => await PingTunnel(tunnel));
                ping.Margin = new Thickness(6, 0, 0, 0);
                ping.Padding = new Thickness(6, 0, 6, 1);
                DockPanel.SetDock(ping, Dock.Right);
                row.Children.Add(ping);
                if (pings.TryGetValue(tunnel, out var result))
                {
                    var time = Text(result.Item1, 11, Brush(result.Item2));
                    time.VerticalAlignment = VerticalAlignment.Center;
                    DockPanel.SetDock(time, Dock.Right);
                    row.Children.Add(time);
                }
                var name = Text(tunnel.Name);
                name.VerticalAlignment = VerticalAlignment.Center;
                name.TextWrapping = TextWrapping.NoWrap;
                name.TextTrimming = TextTrimming.CharacterEllipsis;
                row.Children.Add(name);
                var item = new ListBoxItem { Content = row, Tag = tunnel };
                list.Items.Add(item);
                if (tunnel.Name == select) list.SelectedItem = item;
            }
            ShowSubscriptions();
            if (list.SelectedItem == null && list.Items.Count > 0) list.SelectedIndex = 0;
            ShowDetails();
        }

        private static IEnumerable<KeyValuePair<string, string>> Values(string config, string section) =>
            (Regex.Match(config, @"(?is)\[" + section + @"\](.*?)(\[|\z)").Groups[1].Value)
            .Split('\n').Select(l => l.Split('#')[0].Split(new[] { '=' }, 2)).Where(p => p.Length == 2)
            .Select(p => new KeyValuePair<string, string>(p[0].Trim(), p[1].Trim()));

        private static string Value(string config, string section, string key) => string.Join(", ",
            Values(config, section).Where(p => p.Key.Equals(key, StringComparison.OrdinalIgnoreCase)).Select(p => p.Value));

        private TextBlock Row(Panel panel, string label, string value)
        {
            var grid = new Grid { Margin = new Thickness(0, 2, 0, 2) };
            grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(150) });
            grid.ColumnDefinitions.Add(new ColumnDefinition());
            grid.Children.Add(Text(label + ":", 13, Brush("#B9A9AB")));
            var box = Text(value);
            box.FlowDirection = FlowDirection.LeftToRight;
            box.HorizontalAlignment = HorizontalAlignment.Left;
            Grid.SetColumn(box, 1);
            grid.Children.Add(box);
            if (value != "") panel.Children.Add(grid);
            else if (value == "") { grid.Visibility = Visibility.Collapsed; panel.Children.Add(grid); }
            return box;
        }

        private static void Set(TextBlock box, string value)
        {
            box.Text = value;
            ((Grid)box.Parent).Visibility = value == "" ? Visibility.Collapsed : Visibility.Visible;
        }

        private void ShowDetails()
        {
            if (details == null) return;
            details.Children.Clear();
            ring = null;
            var tunnel = Selected;
            if (tunnel == null)
            {
                var empty = Text(T("هنوز تانلی نیست. از «افزودن تانل» شروع کنید.", "No tunnels yet. Start with Add Tunnel."), 15);
                empty.Margin = new Thickness(20);
                details.Children.Add(empty);
                return;
            }

            // Plan: ring, data and days.
            var plan = new Grid();
            plan.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            plan.ColumnDefinitions.Add(new ColumnDefinition());
            plan.ColumnDefinitions.Add(new ColumnDefinition());
            var circle = new Grid { Width = 96, Height = 96, Margin = new Thickness(0, 0, 8, 0) };
            ring = new UsageRing();
            circle.Children.Add(ring);
            circle.Children.Add(new Image { Source = logo, Width = 90, Height = 90 });
            plan.Children.Add(circle);
            dataLeft = Text("—", 24);
            daysLeft = Text("—", 24);
            var column = 1;
            foreach (var (value, label) in new[] { (dataLeft, T("حجم باقی‌مانده", "Data left")), (daysLeft, T("روز باقی‌مانده", "Days left")) })
            {
                var stack = new StackPanel { VerticalAlignment = VerticalAlignment.Center };
                value.TextAlignment = TextAlignment.Center;
                stack.Children.Add(value);
                var caption = Text(label, 12, Brushes.Gray);
                caption.TextAlignment = TextAlignment.Center;
                stack.Children.Add(caption);
                Grid.SetColumn(stack, column++);
                plan.Children.Add(stack);
            }
            var card = new StackPanel();
            card.Children.Add(plan);
            used = Text("", 12);
            used.Margin = new Thickness(0, 4, 0, 0);
            card.Children.Add(used);
            linkButton = Btn(T("＋ افزودن لینک اشتراک این کانفیگ", "＋ Add this config's subscription link"), () => AddLink(tunnel));
            linkButton.HorizontalAlignment = HorizontalAlignment.Left;
            card.Children.Add(linkButton);
            details.Children.Add(new GroupBox { Header = T("اشتراک", "Subscription"), Content = card });

            var iface = new StackPanel();
            state = Row(iface, T("وضعیت", "Status"), "-");
            Row(iface, T("کلید عمومی", "Public key"), Keys.Public(Settings.PrivateKey(tunnel.Config)));
            Row(iface, T("پورت", "Listen port"), Value(tunnel.Config, "Interface", "ListenPort"));
            Row(iface, "MTU", Value(tunnel.Config, "Interface", "MTU"));
            Row(iface, T("آدرس‌ها", "Addresses"), Value(tunnel.Config, "Interface", "Address"));
            Row(iface, T("سرورهای DNS", "DNS servers"), Value(tunnel.Config, "Interface", "DNS"));
            activate = Btn("", async () => await Toggle(tunnel));
            activate.HorizontalAlignment = HorizontalAlignment.Left;
            activate.Margin = new Thickness(150, 4, 0, 2);
            iface.Children.Add(activate);
            details.Children.Add(new GroupBox { Header = T("اینترفیس: ", "Interface: ") + tunnel.Name, Content = iface });

            var peer = new StackPanel();
            Row(peer, T("کلید عمومی", "Public key"), Value(tunnel.Config, "Peer", "PublicKey"));
            Row(peer, T("کلید اشتراکی", "Preshared key"), Value(tunnel.Config, "Peer", "PresharedKey") == "" ? "" : T("فعال", "enabled"));
            Row(peer, "Allowed IPs", Value(tunnel.Config, "Peer", "AllowedIPs"));
            Row(peer, "Endpoint", Value(tunnel.Config, "Peer", "Endpoint"));
            Row(peer, "Persistent keepalive", Value(tunnel.Config, "Peer", "PersistentKeepalive"));
            handshake = Row(peer, T("آخرین دست‌دهی", "Latest handshake"), "");
            rxTx = Row(peer, T("ترافیک", "Transfer"), "");
            details.Children.Add(new GroupBox { Header = "Peer", Content = peer });

            var edit = Btn(T("ویرایش", "Edit"), () => Edit(tunnel));
            edit.HorizontalAlignment = HorizontalAlignment.Right;
            details.Children.Add(edit);
            ShowState();
            ShowPlan();
        }

        private void ShowState()
        {
            if (connect != null)
            {
                connect.Content = active == null ? T("اتصال", "Connect") : T("قطع اتصال", "Disconnect");
                connect.Background = Brush(active == null ? "#E50914" : "#1F5C3A");
                connect.IsEnabled = !busy && (active != null || Selected != null);
                proxyInfo.Text = proxy == null ? "" : $"HTTP 127.0.0.1:{proxy.HttpPort}   SOCKS 127.0.0.1:{proxy.SocksPort}";
            }
            var tunnel = Selected;
            if (tunnel == null || ring == null) return;
            var on = tunnel.Name == active;
            state.Text = on ? T("● فعال", "● Active") : T("○ غیرفعال", "○ Inactive");
            state.Foreground = Brush(on ? "#35D07F" : "#999999");
            activate.Content = on ? T("قطع", "Disconnect") : T("اتصال", "Connect");
            activate.IsEnabled = !busy;
            if (!on)
            {
                Set(handshake, "");
                Set(rxTx, "");
            }
        }

        private static string Size(double bytes) =>
            bytes >= 1 << 30 ? $"{bytes / (1 << 30):0.00} GiB" :
            bytes >= 1 << 20 ? $"{bytes / (1 << 20):0.00} MiB" : $"{bytes / 1024:0.00} KiB";

        private void ShowPlan()
        {
            var tunnel = Selected;
            if (tunnel == null || ring == null) return;
            var link = settings.Link(tunnel.Url);
            linkButton.Visibility = link == null ? Visibility.Visible : Visibility.Collapsed;
            if (link != null && link.Url != shownLink)
            {
                if (shownLink != null)
                    ((UIElement)ring.Parent).BeginAnimation(OpacityProperty, new DoubleAnimation(0.1, 1, TimeSpan.FromMilliseconds(450)));
                shownLink = link.Url;
            }
            if (link == null || !link.HasUsage)
            {
                ring.Fraction = 0;
                dataLeft.Text = daysLeft.Text = "—";
                used.Text = link == null ? T("این کانفیگ لینک اشتراک ندارد.", "This config has no subscription link.") : "";
            }
            else
            {
                var total = link.Used + (tunnel.Name == active ? pending : 0);
                var remaining = Math.Max(0, link.Total - total);
                ring.Fraction = link.Total <= 0 ? 1 : (double)remaining / link.Total;
                used.Text = T("مصرف‌شده: ", "Used: ") + Size(total);
                dataLeft.Text = link.Total <= 0 ? T("نامحدود", "Unlimited") : Size(remaining);
                var seconds = link.Expire - DateTimeOffset.UtcNow.ToUnixTimeSeconds();
                daysLeft.Text = link.Expire <= 0 ? T("نامحدود", "Unlimited")
                    : seconds <= 0 ? T("تمام شده", "Expired") : ((seconds + 86399) / 86400).ToString();
            }
            ring.InvalidateVisual();
        }

        private string FindActive()
        {
            if (proxy != null) return proxy.Alive ? proxy.Name : null;
            var running = new HashSet<string>(ServiceController.GetServices()
                .Where(s => s.ServiceName.StartsWith("WireGuardTunnel$") &&
                    (s.Status == ServiceControllerStatus.Running || s.Status == ServiceControllerStatus.StartPending))
                .Select(s => s.ServiceName), StringComparer.OrdinalIgnoreCase);
            return settings.Tunnels.FirstOrDefault(t => running.Contains(ServiceName(t.Name)))?.Name;
        }

        private void SaveSettings() => Store.Save(settings);

        private void ClearSystemProxy()
        {
            try { SystemProxy.Restore(settings, SaveSettings); }
            catch (Exception e) { MessageBox.Show(e.Message, "Void Wire"); }
        }

        private void StopProxy()
        {
            if (proxy == null) return;
            ClearSystemProxy();
            proxy.Stop();
            proxy = null;
        }

        private async Task SetMode(string mode)
        {
            if (busy || pinging || settings.Mode == mode)
            {
                ShowMode();
                return;
            }
            var connected = settings.Tunnels.FirstOrDefault(t => t.Name == active);
            if (connected != null) await Deactivate();
            settings.Mode = mode;
            SaveSettings();
            ShowMode();
            if (connected != null) await Toggle(connected);
        }

        private void ShowMode()
        {
            tunChoice.IsChecked = settings.Mode == "tun";
            proxyChoice.IsChecked = settings.Mode == "proxy";
        }

        /// <param name="system">False for a test connection, which leaves the Windows proxy alone.</param>
        private async Task Toggle(TunnelInfo tunnel, bool system = true)
        {
            if (busy) return;
            if (tunnel.Name == active) { await Deactivate(); return; }
            var previous = active;
            await Run(() =>
            {
                // One tunnel at a time, like WireGuard itself.
                if (proxy != null) StopProxy();
                else if (previous != null) Tunnel.Service.Remove(ConfigPath(previous), true);
                lastBytes = -1;
                if (settings.Mode == "proxy")
                {
                    proxy = Proxy.Start(tunnel.Name, tunnel.Config);
                    if (system) SystemProxy.Set(settings, proxy.HttpPort, SaveSettings);
                }
                else
                {
                    File.WriteAllText(ConfigPath(tunnel.Name), tunnel.Config);
                    Tunnel.Service.Add(ConfigPath(tunnel.Name), true);
                }
            });
        }

        private async Task Deactivate()
        {
            var name = active;
            if (name == null) return;
            await Run(() =>
            {
                if (proxy != null) StopProxy();
                else Tunnel.Service.Remove(ConfigPath(name), true);
            });
        }

        private async Task Run(Action action)
        {
            busy = true;
            ShowState();
            try { await Task.Run(action); }
            catch (Exception e) { MessageBox.Show(e.Message, "Void Wire"); }
            busy = false;
            Refresh();
        }

        private void Refresh()
        {
            if (proxy != null && !proxy.Alive)
            {
                StopProxy();
                tray.ShowBalloonTip(8000, "Void Wire", T("پروکسی متوقف شد. گزارش را ببینید.", "The proxy stopped. See the log."), Forms.ToolTipIcon.Warning);
            }
            var now = FindActive();
            if (now != active)
            {
                active = now;
                pending = 0;
                lastBytes = -1;
                lastFetch = DateTime.MinValue;
                ShowList(Selected?.Name);
                tray.Text = active == null ? "Void Wire" : "Void Wire: " + active;
            }
            ShowState();
        }

        private async Task Tick()
        {
            if (busy) return;
            Refresh();
            if (active != null)
            {
                try
                {
                    ulong rx = 0, tx = 0;
                    var last = DateTime.MinValue;
                    if (proxy != null)
                    {
                        var running = proxy;
                        var stats = await running.Stats();
                        if (running != proxy) return;
                        rx = stats.Item1;
                        tx = stats.Item2;
                        last = stats.Item3;
                    }
                    else
                        foreach (var peer in Tunnel.Service.GetAdapter(ConfigPath(active)).GetConfiguration().Peers)
                        {
                            rx += peer.RxBytes;
                            tx += peer.TxBytes;
                            if (peer.LastHandshake > last) last = peer.LastHandshake;
                        }
                    var bytes = (long)(rx + tx);
                    if (lastBytes >= 0 && bytes >= lastBytes) pending += bytes - lastBytes;
                    lastBytes = bytes;
                    if (Selected?.Name == active && ring != null)
                    {
                        Set(handshake, last == DateTime.MinValue ? "" :
                            $"{Math.Max(0, (int)(DateTime.UtcNow - last.ToUniversalTime()).TotalSeconds)} {T("ثانیه پیش", "seconds ago")}");
                        Set(rxTx, $"{Size(rx)} received, {Size(tx)} sent");
                    }
                }
                catch (Exception)
                {
                    // The adapter is still coming up.
                }
            }
            ShowPlan();
            ShowLog();
            Warn();
            var link = settings.Link(Selected?.Url);
            if (link != null && DateTime.UtcNow - lastFetch > TimeSpan.FromSeconds(15))
            {
                lastFetch = DateTime.UtcNow;
                try
                {
                    await Store.Update(link, true);
                    if (Selected?.Name == active) pending = 0;
                    Store.Save(settings);
                }
                catch (Exception)
                {
                    // Offline: keep the last figures.
                }
            }
        }

        private void ShowLog()
        {
            while (Proxy.Lines.TryDequeue(out var line))
            {
                log.AppendText(line + Environment.NewLine);
                log.ScrollToEnd();
            }
            if (log.Text.Length > 200000) log.Text = log.Text.Substring(log.Text.Length - 100000);
            try
            {
                if (ringlog == null) ringlog = new Tunnel.Ringlogger(Path.Combine(Store.Folder, "log.bin"), "GUI");
                var lines = ringlog.FollowFromCursor(ref logCursor);
                if (lines.Count == 0) return;
                log.AppendText(string.Join(Environment.NewLine, lines) + Environment.NewLine);
                if (log.Text.Length > 200000) log.Text = log.Text.Substring(log.Text.Length - 100000);
                log.ScrollToEnd();
            }
            catch (IOException)
            {
            }
        }

        private void SaveLog()
        {
            var dialog = new Microsoft.Win32.SaveFileDialog { FileName = "voidwire-log.txt", Filter = "Text|*.txt" };
            if (dialog.ShowDialog(this) == true) File.WriteAllText(dialog.FileName, log.Text);
        }

        private void ShowAddMenu(Button anchor)
        {
            var menu = new Forms.ContextMenuStrip { RightToLeft = Persian ? Forms.RightToLeft.Yes : Forms.RightToLeft.No };
            menu.Items.Add("Import from clipboard\tCtrl+V", null, (s, e) => ImportClipboard());
            menu.Items.Add(T("افزودن لینک اشتراک…", "Add subscription link…"), null, (s, e) => AddLink(null));
            menu.Items.Add(T("وارد کردن تانل از فایل…\tCtrl+O", "Import tunnel(s) from file…\tCtrl+O"), null, (s, e) => ImportFiles());
            menu.Items.Add(T("تانل خالی…\tCtrl+N", "Add empty tunnel…\tCtrl+N"), null, (s, e) => AddEmpty());
            menu.Show(Forms.Cursor.Position);
        }

        private string AskLink(string title)
        {
            var input = new TextBox { Margin = new Thickness(12), MinWidth = 380, FlowDirection = FlowDirection.LeftToRight };
            var ok = new Button { Content = "OK", IsDefault = true, Margin = new Thickness(12), HorizontalAlignment = HorizontalAlignment.Right };
            var panel = new StackPanel();
            panel.Children.Add(input);
            panel.Children.Add(ok);
            var dialog = Dialog(title, panel);
            dialog.SizeToContent = SizeToContent.WidthAndHeight;
            ok.Click += (s, e) => dialog.DialogResult = true;
            input.Focus();
            return dialog.ShowDialog() == true ? input.Text.Trim() : null;
        }

        private Window Dialog(string title, object content) => new Window
        {
            Title = title, Content = content, Owner = this, Background = Background, Foreground = Brushes.White,
            WindowStartupLocation = WindowStartupLocation.CenterOwner, FlowDirection = FlowDirection
        };

        /// <summary>With <paramref name="tunnel"/>, the link is added to show the figures of that config.</summary>
        private async void AddLink(TunnelInfo tunnel)
        {
            var url = AskLink(tunnel == null ? T("لینک اشتراک", "Subscription link")
                : T("لینک اشتراک ", "Subscription link for ") + tunnel.Name);
            if (url == null) return;
            await AddLink(url, tunnel);
        }

        private async Task AddLink(string url, TunnelInfo tunnel)
        {
            if (!url.StartsWith("https://"))
            {
                MessageBox.Show(T("لینک باید با https:// شروع شود", "The link must start with https://"), "Void Wire");
                return;
            }
            var link = settings.Link(url) ?? new Subscription { Url = url };
            try
            {
                // With a config already there, figures alone are enough.
                await Store.Update(link, tunnel != null);
                if (tunnel != null && !link.HasUsage) throw new InvalidDataException("This link reports no usage");
            }
            catch (Exception e)
            {
                MessageBox.Show(e.Message, "Void Wire");
                return;
            }
            if (!settings.Subscriptions.Contains(link)) settings.Subscriptions.Add(link);
            if (tunnel != null) tunnel.Url = url;
            else settings.Apply(link);
            Store.Save(settings);
            ShowList(tunnel?.Name ?? settings.Tunnels.LastOrDefault(t => t.Url == url)?.Name);
        }

        private async Task UpdateLinks(bool loud)
        {
            string failure = null;
            var selected = Selected?.Name;
            foreach (var link in settings.Subscriptions.ToList())
            {
                // A link that only reports figures for a file config brings no tunnels of its own.
                try
                {
                    await Store.Update(link, !settings.Tunnels.Any(t => t.Url == link.Url && t.FromLink));
                    settings.Apply(link);
                }
                catch (Exception e) { failure = e.Message; }
            }
            Store.Save(settings);
            ShowList(selected);
            if (loud && failure != null) MessageBox.Show(failure, "Void Wire");
        }

        private async void ImportFiles(string[] paths = null)
        {
            if (paths == null)
            {
                var dialog = new Microsoft.Win32.OpenFileDialog { Filter = "WireGuard|*.conf;*.zip|*.*|*.*", Multiselect = true };
                if (dialog.ShowDialog(this) != true) return;
                paths = dialog.FileNames;
            }
            var found = new List<KeyValuePair<string, string>>();
            try
            {
                foreach (var file in paths)
                {
                    if (file.EndsWith(".zip", StringComparison.OrdinalIgnoreCase))
                        using (var zip = ZipFile.OpenRead(file))
                            foreach (var entry in zip.Entries.Where(x => x.Name.EndsWith(".conf", StringComparison.OrdinalIgnoreCase) && x.Length < 65536))
                                using (var reader = new StreamReader(entry.Open()))
                                    found.Add(new KeyValuePair<string, string>(Path.GetFileNameWithoutExtension(entry.Name), reader.ReadToEnd()));
                    else if (new FileInfo(file).Length < 65536)
                        found.Add(new KeyValuePair<string, string>(Path.GetFileNameWithoutExtension(file), File.ReadAllText(file)));
                }
            }
            catch (Exception e)
            {
                MessageBox.Show(e.Message, "Void Wire");
                return;
            }
            await AddConfigs(found);
        }

        private async Task AddConfigs(IEnumerable<KeyValuePair<string, string>> found)
        {
            var added = new List<TunnelInfo>();
            var links = new List<string>();
            foreach (var file in found)
            {
                var problem = Check(file.Value);
                if (problem != null) { MessageBox.Show(file.Key + ": " + problem, "Void Wire"); continue; }
                var tunnel = new TunnelInfo { Name = settings.FreeName(file.Key), Config = file.Value };
                settings.Tunnels.Add(tunnel);
                added.Add(tunnel);
                links.Add(Regex.Match(file.Value, @"(?im)^[ \t]*#[ \t]*Subscription[ \t]*[=:][ \t]*(https://\S+)").Groups[1].Value);
            }
            if (added.Count == 0) return;
            Store.Save(settings);
            ShowList(added[0].Name);
            for (var i = 0; i < added.Count; i++)
                if (links[i] != "") await AddLink(links[i], added[i]);
        }

        /// <summary>A subscription link, wireguard:// links or the text of a config file.</summary>
        private async void ImportClipboard()
        {
            var text = Clipboard.ContainsText() ? Clipboard.GetText().Trim() : "";
            if (text.StartsWith("https://") && !text.Any(char.IsWhiteSpace))
            {
                await AddLink(text, null);
                return;
            }
            var found = text.Contains("[Interface]")
                ? new List<KeyValuePair<string, string>> { new KeyValuePair<string, string>("tunnel", text) }
                : Store.Parse(text).Select(e => new KeyValuePair<string, string>(e.Name, e.Config)).ToList();
            if (found.Count == 0)
                MessageBox.Show(T("کانفیگ یا لینکی در کلیپ‌بورد نیست", "No config or link in the clipboard"), "Void Wire");
            else
                await AddConfigs(found);
        }

        /// <summary>Times the config that is up, or connects one just for the test.</summary>
        private async Task PingTunnel(TunnelInfo tunnel)
        {
            if (pinging || busy) return;
            var temporary = tunnel.Name != active;
            if (temporary && active != null)
            {
                MessageBox.Show(T("برای تست کانفیگ دیگر، اول وی‌پی‌ان را خاموش کن", "Disconnect first to test another config"), "Void Wire");
                return;
            }
            pinging = true;
            var selected = Selected?.Name;
            pings[tunnel] = Tuple.Create("…", "#CCCCCC");
            ShowList(selected);
            long? time = null;
            try
            {
                if (temporary) await Toggle(tunnel, false);
                if (tunnel.Name == active)
                {
                    await Task.Delay(1000);
                    var port = proxy?.HttpPort;
                    time = await Task.Run(() => Ping.Measure(port));
                }
            }
            finally
            {
                if (temporary && tunnel.Name == active) await Deactivate();
                pings[tunnel] = time == null ? Tuple.Create(T("بی‌پاسخ", "No answer"), "#FF5252")
                    : Tuple.Create(time + " ms", time <= 250 ? "#3DDC84" : time <= 600 ? "#FFC107" : "#FF5252");
                pinging = false;
                ShowList(Selected?.Name);
            }
        }

        /// <summary>One balloon from the tray when a plan is running out.</summary>
        private void Warn()
        {
            foreach (var link in settings.Subscriptions.Where(l => l.HasUsage))
            {
                const long gib = 1L << 30;
                var left = link.Total - link.Used;
                if (link.Total > 0 && left <= Math.Min(gib, link.Total / 10) && warned.Add("data" + link.Url))
                    tray.ShowBalloonTip(8000, "Void Wire", left <= 0 ? T("حجم تمام شد", "Your data is used up")
                        : T("حجم رو به پایان است", "Your data is running low"), Forms.ToolTipIcon.Warning);
                var seconds = link.Expire - DateTimeOffset.UtcNow.ToUnixTimeSeconds();
                if (link.Expire > 0 && seconds <= 3 * 86400 && warned.Add("time" + link.Url))
                    tray.ShowBalloonTip(8000, "Void Wire", seconds <= 0 ? T("اشتراک تمام شده", "Your subscription has expired")
                        : T("اشتراک رو به پایان است", "Your subscription ends soon"), Forms.ToolTipIcon.Warning);
            }
        }

        private void ShowSubscriptions()
        {
            if (subscriptions == null) return;
            subscriptions.Children.Clear();
            var add = Btn(T("＋ افزودن لینک اشتراک", "＋ Add subscription link"), () => AddLink(null));
            add.HorizontalAlignment = HorizontalAlignment.Left;
            add.Margin = new Thickness(0, 0, 0, 10);
            subscriptions.Children.Add(add);
            foreach (var link in settings.Subscriptions.ToList())
            {
                var row = new DockPanel { Margin = new Thickness(0, 0, 0, 6) };
                var remove = Btn(T("حذف", "Remove"), async () => await RemoveLink(link));
                DockPanel.SetDock(remove, Dock.Right);
                row.Children.Add(remove);
                var names = string.Join("، ", settings.Tunnels.Where(t => t.Url == link.Url).Select(t => t.Name));
                // The link itself is a password, so only its server is shown.
                var host = Uri.TryCreate(link.Url, UriKind.Absolute, out var uri) ? uri.Host : "?";
                var label = Text(host + (names == "" ? "" : "  —  " + names));
                label.VerticalAlignment = VerticalAlignment.Center;
                row.Children.Add(label);
                subscriptions.Children.Add(row);
            }
        }

        /// <summary>Forgets a link and deletes the tunnels it made.</summary>
        private async Task RemoveLink(Subscription link)
        {
            if (busy || MessageBox.Show(T("این اشتراک و کانفیگ‌هایش حذف شوند؟", "Remove this subscription and its configs?"),
                    "Void Wire", MessageBoxButton.YesNo) != MessageBoxResult.Yes)
                return;
            var gone = settings.Tunnels.Where(t => t.Url == link.Url && t.FromLink).ToList();
            if (gone.Any(t => t.Name == active)) await Deactivate();
            foreach (var tunnel in gone)
            {
                File.Delete(ConfigPath(tunnel.Name));
                settings.Tunnels.Remove(tunnel);
            }
            foreach (var tunnel in settings.Tunnels.Where(t => t.Url == link.Url)) tunnel.Url = null;
            settings.Subscriptions.Remove(link);
            Store.Save(settings);
            ShowList(null);
        }

        private UIElement SettingsPage()
        {
            var page = new StackPanel { Margin = new Thickness(16) };
            void Item(UIElement element)
            {
                ((FrameworkElement)element).HorizontalAlignment = HorizontalAlignment.Left;
                ((FrameworkElement)element).Margin = new Thickness(0, 0, 0, 10);
                page.Children.Add(element);
            }
            Item(Text($"Void Wire {Updater.Current.Major}.{Updater.Current.Minor}.{Updater.Current.Build}", 18));
            Item(Btn(Persian ? "زبان: English" : "Language: فارسی", () =>
            {
                settings.Language = Persian ? "en" : "fa";
                Store.Save(settings);
                Build(Selected?.Name);
            }));
            Item(Btn(T("بررسی آپدیت برنامه", "Check for app update"), async () => await CheckUpdate(true)));
            return page;
        }

        private async Task CheckUpdate(bool loud)
        {
            try
            {
                newer = await Updater.Check();
                if (newer == null)
                {
                    if (loud) MessageBox.Show(T("آخرین نسخه را داری", "You have the latest version"), "Void Wire");
                    return;
                }
                if (MessageBox.Show(T("نسخه جدید آماده است. نصب شود؟", "A new version is available. Install it now?"),
                        "Void Wire", MessageBoxButton.YesNo) != MessageBoxResult.Yes)
                    return;
                if (active != null) await Deactivate();
                await Updater.Install(newer);
                Updater.Restart();
                quitting = true;
                tray.Visible = false;
                tray.Dispose();
                Application.Current.Shutdown();
            }
            catch (Exception e)
            {
                if (loud) MessageBox.Show(e.Message, "Void Wire");
            }
        }

        // Scripts in a config would run with full system rights, so they are refused.
        private string Check(string config)
        {
            if (Regex.IsMatch(config, @"(?im)^\s*(PreUp|PostUp|PreDown|PostDown)\s*=")) return T("اسکریپت مجاز نیست", "Scripts are not allowed");
            if (Keys.Public(Settings.PrivateKey(config)) == "") return T("کلید خصوصی درست نیست", "Invalid private key");
            return null;
        }

        private void AddEmpty()
        {
            var tunnel = new TunnelInfo { Name = settings.FreeName("tunnel"), Config = "[Interface]\r\nPrivateKey = " + Keys.NewPrivate() + "\r\n" };
            Edit(tunnel);
        }

        private async void Edit(TunnelInfo tunnel)
        {
            var isNew = !settings.Tunnels.Contains(tunnel);
            var name = new TextBox { Text = tunnel.Name, MaxLength = 15, FlowDirection = FlowDirection.LeftToRight };
            var key = new TextBox { IsReadOnly = true, Text = Keys.Public(Settings.PrivateKey(tunnel.Config)), FlowDirection = FlowDirection.LeftToRight };
            var config = new TextBox
            {
                Text = tunnel.Config.Replace("\r\n", "\n").Replace("\n", "\r\n"), AcceptsReturn = true, FontFamily = new FontFamily("Consolas"),
                VerticalScrollBarVisibility = ScrollBarVisibility.Auto, HorizontalScrollBarVisibility = ScrollBarVisibility.Auto,
                FlowDirection = FlowDirection.LeftToRight, Margin = new Thickness(0, 8, 0, 8)
            };
            config.TextChanged += (s, e) => key.Text = Keys.Public(Settings.PrivateKey(config.Text));

            // WireGuard for Windows blocks other traffic exactly when a /0 route is used.
            const string whole = "0.0.0.0/0", halves = "0.0.0.0/1, 128.0.0.0/1";
            var block = new CheckBox
            {
                Content = T("مسدود کردن ترافیک خارج از تانل (kill-switch)", "Block untunneled traffic (kill-switch)"),
                IsChecked = config.Text.Contains(whole), IsEnabled = config.Text.Contains(whole) || config.Text.Contains(halves)
            };
            block.Click += (s, e) => config.Text = block.IsChecked == true
                ? config.Text.Replace(halves, whole).Replace("::/1, 8000::/1", "::/0")
                : config.Text.Replace(whole, halves).Replace("::/0", "::/1, 8000::/1");

            var panel = new DockPanel { Margin = new Thickness(12) };
            var top = new StackPanel();
            top.Children.Add(Text(T("نام:", "Name:")));
            top.Children.Add(name);
            top.Children.Add(Text(T("کلید عمومی:", "Public key:")));
            top.Children.Add(key);
            DockPanel.SetDock(top, Dock.Top);
            panel.Children.Add(top);
            var bottom = new DockPanel();
            var buttons = new StackPanel { Orientation = Orientation.Horizontal };
            var save = new Button { Content = T("ذخیره", "Save"), Margin = new Thickness(6, 0, 0, 0), IsDefault = false };
            var cancel = new Button { Content = T("انصراف", "Cancel"), Margin = new Thickness(6, 0, 0, 0), IsCancel = true };
            buttons.Children.Add(save);
            buttons.Children.Add(cancel);
            DockPanel.SetDock(buttons, Dock.Right);
            bottom.Children.Add(buttons);
            bottom.Children.Add(block);
            DockPanel.SetDock(bottom, Dock.Bottom);
            panel.Children.Add(bottom);
            panel.Children.Add(config);

            var dialog = Dialog(isNew ? T("تانل جدید", "Create new tunnel") : T("ویرایش تانل", "Edit tunnel"), panel);
            dialog.Width = 560;
            dialog.Height = 460;
            var newName = tunnel.Name;
            save.Click += (s, e) =>
            {
                newName = name.Text.Trim();
                var problem = Check(config.Text);
                if (!Regex.IsMatch(newName, "^[a-zA-Z0-9_=+.-]{1,15}$")) problem = T("نام نامعتبر است", "Invalid name");
                else if (settings.Tunnels.Any(t => t != tunnel && string.Equals(t.Name, newName, StringComparison.OrdinalIgnoreCase)))
                    problem = T("این نام تکراری است", "That name is taken");
                if (problem != null) MessageBox.Show(problem, "Void Wire");
                else dialog.DialogResult = true;
            };
            if (dialog.ShowDialog() != true) return;
            var wasActive = !isNew && tunnel.Name == active;
            if (wasActive) await Deactivate();
            tunnel.Name = newName;
            tunnel.Config = config.Text;
            if (isNew) settings.Tunnels.Add(tunnel);
            Store.Save(settings);
            ShowList(tunnel.Name);
            if (wasActive) await Toggle(tunnel);
        }

        private async Task DeleteSelected()
        {
            var tunnel = Selected;
            if (tunnel == null || busy) return;
            if (MessageBox.Show(T("این تانل حذف شود؟ ", "Delete this tunnel? ") + tunnel.Name, "Void Wire", MessageBoxButton.YesNo) != MessageBoxResult.Yes)
                return;
            if (tunnel.Name == active) await Deactivate();
            File.Delete(ConfigPath(tunnel.Name));
            settings.Delete(tunnel);
            Store.Save(settings);
            ShowList(null);
        }

        private void Export()
        {
            if (settings.Tunnels.Count == 0) return;
            var dialog = new Microsoft.Win32.SaveFileDialog { FileName = "voidwire-export.zip", Filter = "Zip|*.zip" };
            if (dialog.ShowDialog(this) != true) return;
            File.Delete(dialog.FileName);
            using (var zip = ZipFile.Open(dialog.FileName, ZipArchiveMode.Create))
                foreach (var tunnel in settings.Tunnels)
                    using (var writer = new StreamWriter(zip.CreateEntry(tunnel.Name + ".conf").Open()))
                        writer.Write(tunnel.Config);
        }
    }
}
