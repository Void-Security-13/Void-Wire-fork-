using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.ServiceProcess;
using System.Threading.Tasks;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using System.Windows.Threading;

namespace VoidWire
{
    /// <summary>Remaining share of the plan: starts full and empties.</summary>
    public class UsageRing : FrameworkElement
    {
        public double Fraction;

        protected override void OnRender(DrawingContext dc)
        {
            var center = new Point(ActualWidth / 2, ActualHeight / 2);
            var radius = Math.Min(center.X, center.Y) - 8;
            dc.DrawEllipse(null, new Pen(MainWindow.Brush("#2A0A0A"), 10), center, radius, radius);
            var pen = new Pen(MainWindow.Brush("#FF1414"), 10);
            if (Fraction >= 1) { dc.DrawEllipse(null, pen, center, radius, radius); return; }
            if (Fraction <= 0) return;
            // Any use at all leaves a gap that can be seen.
            var angle = Math.Min(Fraction * 360, 352) * Math.PI / 180;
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
        private const string TunnelName = "VoidWire";
        private const string ServiceName = "WireGuardTunnel$" + TunnelName;
        private const string Telegram = "https://t.me/VoidSecurity13";
        private static string ConfigPath => Path.Combine(Store.Folder, TunnelName + ".conf");

        private Settings settings;
        private Subscription current;
        private Entry chosen;
        private bool busy;
        private ulong lastRx, lastTx;
        private DateTime lastSample, lastFetch;
        private readonly UsageRing ring = new UsageRing { Width = 190, Height = 190 };
        private readonly TextBlock used = Text(13), left = Text(26), days = Text(26), status = Text(14), speed = Text(13);
        private readonly StackPanel list = new StackPanel();
        private readonly Button connect = new Button();

        public static SolidColorBrush Brush(string color) => new SolidColorBrush((Color)ColorConverter.ConvertFromString(color));

        private static TextBlock Text(double size) => new TextBlock
        {
            FontSize = size, Foreground = Brushes.White, TextAlignment = TextAlignment.Center, TextWrapping = TextWrapping.Wrap
        };

        private bool Persian => settings.Language == "fa";
        private string T(string fa, string en) => Persian ? fa : en;

        public MainWindow()
        {
            Store.Prepare();
            settings = Store.Load();
            current = settings.Subscriptions.FirstOrDefault();
            chosen = current?.Entries.FirstOrDefault();
            Title = "Void Wire";
            Width = 440;
            Height = 760;
            MinWidth = 400;
            MinHeight = 600;
            Background = Brush("#080101");
            Icon = new BitmapImage(new Uri("pack://application:,,,/dragon.png"));
            FontFamily = new FontFamily("Segoe UI");
            MakeButton(connect, "", async () => await Toggle());
            Build();
            var timer = new DispatcherTimer { Interval = TimeSpan.FromSeconds(1) };
            timer.Tick += async (s, e) => await Tick();
            timer.Start();
            Loaded += async (s, e) => await Refresh(false);
        }

        private Button MakeButton(Button button, string text, Action click, bool small = false)
        {
            button.Content = text;
            button.Foreground = Brushes.White;
            button.Background = Brush(small ? "#2A0A0A" : "#C40F0F");
            button.BorderBrush = Brush("#FF1919");
            button.Padding = new Thickness(small ? 10 : 20, small ? 4 : 10, small ? 10 : 20, small ? 4 : 10);
            button.Margin = new Thickness(4);
            button.Cursor = Cursors.Hand;
            button.Click += (s, e) => click();
            return button;
        }

        private static void Detach(FrameworkElement element) => (element.Parent as Panel)?.Children.Remove(element);

        private void Build()
        {
            foreach (var e in new FrameworkElement[] { ring, used, left, days, status, speed, list, connect }) Detach(e);
            FlowDirection = Persian ? FlowDirection.RightToLeft : FlowDirection.LeftToRight;
            var root = new DockPanel { Margin = new Thickness(14) };

            var bar = new WrapPanel { HorizontalAlignment = HorizontalAlignment.Center };
            bar.Children.Add(MakeButton(new Button(), T("افزودن اشتراک", "Add link"), AddLink, true));
            bar.Children.Add(MakeButton(new Button(), T("حذف اشتراک", "Remove link"), RemoveLink, true));
            bar.Children.Add(MakeButton(new Button(), T("آپدیت", "Update"), async () => await Refresh(true), true));
            bar.Children.Add(MakeButton(new Button(), T("English", "فارسی"), () =>
            {
                settings.Language = Persian ? "en" : "fa";
                Store.Save(settings);
                Build();
            }, true));
            DockPanel.SetDock(bar, Dock.Top);
            root.Children.Add(bar);

            var footer = Text(12);
            footer.Text = T("ساخته شده توسط تیم VoidSecurity13@", "Made by the VoidSecurity13@ team");
            footer.Foreground = Brush("#FF5A3C");
            footer.Cursor = Cursors.Hand;
            footer.Margin = new Thickness(0, 10, 0, 0);
            footer.MouseLeftButtonUp += (s, e) => Process.Start(new ProcessStartInfo(Telegram) { UseShellExecute = true });
            DockPanel.SetDock(footer, Dock.Bottom);
            root.Children.Add(footer);

            var top = new StackPanel();
            var circle = new Grid { Margin = new Thickness(0, 8, 0, 4) };
            circle.Children.Add(ring);
            circle.Children.Add(new Image { Width = 170, Height = 170, Source = Icon });
            top.Children.Add(circle);
            top.Children.Add(used);
            var figures = new Grid { Margin = new Thickness(0, 10, 0, 10) };
            figures.ColumnDefinitions.Add(new ColumnDefinition());
            figures.ColumnDefinitions.Add(new ColumnDefinition());
            var column = 0;
            foreach (var (value, label) in new[] { (left, T("حجم باقی‌مانده", "Data left")), (days, T("روز باقی‌مانده", "Days left")) })
            {
                var panel = new StackPanel();
                Detach(value);
                panel.Children.Add(value);
                var caption = Text(12);
                caption.Text = label;
                caption.Foreground = Brushes.Gray;
                panel.Children.Add(caption);
                Grid.SetColumn(panel, column++);
                figures.Children.Add(panel);
            }
            top.Children.Add(figures);
            top.Children.Add(status);
            top.Children.Add(speed);
            top.Children.Add(connect);
            DockPanel.SetDock(top, Dock.Top);
            root.Children.Add(top);

            root.Children.Add(new ScrollViewer { Content = list, VerticalScrollBarVisibility = ScrollBarVisibility.Auto });
            Content = root;
            ShowList();
            ShowFigures();
        }

        /// <summary>Tapping a config only picks it; its link's figures come on screen.</summary>
        private void ShowList()
        {
            list.Children.Clear();
            foreach (var subscription in settings.Subscriptions)
                foreach (var entry in subscription.Entries)
                {
                    var picked = chosen != null && entry.Config == chosen.Config;
                    var row = new Border
                    {
                        Child = new TextBlock { Text = entry.Name, Foreground = Brushes.White, FontSize = 14, FlowDirection = FlowDirection.LeftToRight },
                        Padding = new Thickness(14, 10, 14, 10),
                        Margin = new Thickness(0, 3, 0, 3),
                        CornerRadius = new CornerRadius(10),
                        BorderThickness = new Thickness(picked ? 2 : 1),
                        BorderBrush = Brush(picked ? "#FF1414" : "#40FF1919"),
                        Background = Brush(picked ? "#40FF1414" : "#1AFF1414"),
                        Cursor = Cursors.Hand
                    };
                    row.MouseLeftButtonUp += async (s, e) =>
                    {
                        current = subscription;
                        chosen = entry;
                        lastFetch = DateTime.MinValue;
                        ShowList();
                        ShowFigures();
                        // Already connected: move to the config that was just picked.
                        if (IsUp() && !busy) await Connect();
                    };
                    list.Children.Add(row);
                }
        }

        private static string Size(double bytes) => bytes >= 1 << 30
            ? $"{bytes / (1 << 30):0.00} GB"
            : $"{bytes / (1 << 20):0} MB";

        private void ShowFigures()
        {
            if (current == null || !current.HasUsage)
            {
                ring.Fraction = 0;
                used.Text = current == null ? T("لینک اشتراک را اضافه کنید", "Add your subscription link") : "";
                left.Text = days.Text = "—";
            }
            else
            {
                var remaining = Math.Max(0, current.Total - current.Used);
                ring.Fraction = current.Total <= 0 ? 1 : (double)remaining / current.Total;
                used.Text = T("مصرف‌شده: ", "Used: ") + Size(current.Used);
                left.Text = current.Total <= 0 ? T("نامحدود", "Unlimited") : Size(remaining);
                var seconds = current.Expire - DateTimeOffset.UtcNow.ToUnixTimeSeconds();
                days.Text = current.Expire <= 0 ? T("نامحدود", "Unlimited")
                    : seconds <= 0 ? T("تمام شده", "Expired") : ((seconds + 86399) / 86400).ToString();
            }
            ring.InvalidateVisual();
        }

        private static bool IsUp()
        {
            try
            {
                using (var service = new ServiceController(ServiceName))
                    return service.Status == ServiceControllerStatus.Running || service.Status == ServiceControllerStatus.StartPending;
            }
            catch (InvalidOperationException)
            {
                return false;
            }
        }

        private async Task Toggle()
        {
            if (busy) return;
            if (IsUp()) await Run(() => Tunnel.Service.Remove(ConfigPath, true));
            else await Connect();
        }

        private async Task Connect()
        {
            if (chosen == null) return;
            var config = chosen.Config;
            await Run(() =>
            {
                Tunnel.Service.Remove(ConfigPath, true);
                File.WriteAllText(ConfigPath, config);
                Tunnel.Service.Add(ConfigPath, true);
            });
        }

        private async Task Run(Action action)
        {
            busy = true;
            connect.IsEnabled = false;
            try { await Task.Run(action); }
            catch (Exception e) { MessageBox.Show(e.Message, "Void Wire"); }
            finally
            {
                busy = false;
                connect.IsEnabled = true;
            }
        }

        private async Task Tick()
        {
            var up = IsUp();
            connect.Content = up ? T("قطع اتصال", "Disconnect") : T("اتصال", "Connect");
            if (!up)
            {
                status.Text = T("قطع", "Disconnected");
                status.Foreground = Brushes.Gray;
                speed.Text = "";
                lastSample = DateTime.MinValue;
            }
            else
            {
                try
                {
                    // Opened and dropped each time, so a reconnect is never read through a stale handle.
                    var peers = Tunnel.Service.GetAdapter(ConfigPath).GetConfiguration().Peers;
                    ulong rx = 0, tx = 0;
                    var handshake = DateTime.MinValue;
                    foreach (var peer in peers)
                    {
                        rx += peer.RxBytes;
                        tx += peer.TxBytes;
                        if (peer.LastHandshake > handshake) handshake = peer.LastHandshake;
                    }
                    var alive = handshake != DateTime.MinValue && DateTime.UtcNow - handshake < TimeSpan.FromMinutes(3);
                    status.Text = alive ? T("متصل", "Connected") : T("در انتظار سرور…", "Waiting for the server…");
                    status.Foreground = Brush(alive ? "#35D07F" : "#FFB020");
                    var span = (DateTime.UtcNow - lastSample).TotalSeconds;
                    if (lastSample != DateTime.MinValue && rx >= lastRx && tx >= lastTx && span > 0)
                        speed.Text = $"↓ {(rx - lastRx) / span / 1024:0} KB/s    ↑ {(tx - lastTx) / span / 1024:0} KB/s";
                    lastRx = rx;
                    lastTx = tx;
                    lastSample = DateTime.UtcNow;
                }
                catch (Exception)
                {
                    status.Text = T("در حال اتصال…", "Connecting…");
                    status.Foreground = Brush("#FFB020");
                }
            }
            if (current != null && DateTime.UtcNow - lastFetch > TimeSpan.FromSeconds(15))
            {
                lastFetch = DateTime.UtcNow;
                var asked = current;
                try
                {
                    await Store.Update(asked, true);
                    Store.Save(settings);
                    ShowFigures();
                }
                catch (Exception)
                {
                    // Offline: keep the last figures.
                }
            }
        }

        private async Task Refresh(bool loud)
        {
            string failure = null;
            foreach (var subscription in settings.Subscriptions.ToList())
            {
                try { await Store.Update(subscription, false); }
                catch (Exception e) { failure = e.Message; }
            }
            Store.Save(settings);
            // The configs were replaced: keep the same one picked, by name.
            var name = chosen?.Name;
            chosen = current?.Entries.FirstOrDefault(e => e.Name == name) ?? current?.Entries.FirstOrDefault();
            ShowList();
            ShowFigures();
            if (loud && failure != null) MessageBox.Show(failure, "Void Wire");
        }

        private async void AddLink()
        {
            var input = new TextBox { Margin = new Thickness(10), MinWidth = 340 };
            var ok = new Button { Content = "OK", IsDefault = true, Margin = new Thickness(10), Padding = new Thickness(20, 4, 20, 4) };
            var panel = new StackPanel();
            panel.Children.Add(input);
            panel.Children.Add(ok);
            var dialog = new Window
            {
                Title = T("لینک اشتراک", "Subscription link"), Content = panel, Owner = this,
                SizeToContent = SizeToContent.WidthAndHeight, ResizeMode = ResizeMode.NoResize,
                WindowStartupLocation = WindowStartupLocation.CenterOwner
            };
            ok.Click += (s, e) => dialog.DialogResult = true;
            input.Focus();
            if (dialog.ShowDialog() != true) return;
            var url = input.Text.Trim();
            if (!url.StartsWith("https://"))
            {
                MessageBox.Show(T("لینک باید با https:// شروع شود", "The link must start with https://"), "Void Wire");
                return;
            }
            var subscription = settings.Subscriptions.FirstOrDefault(s => s.Url == url) ?? new Subscription { Url = url };
            try
            {
                await Store.Update(subscription, false);
            }
            catch (Exception e)
            {
                MessageBox.Show(e.Message, "Void Wire");
                return;
            }
            if (!settings.Subscriptions.Contains(subscription)) settings.Subscriptions.Add(subscription);
            current = subscription;
            chosen = subscription.Entries.FirstOrDefault();
            Store.Save(settings);
            ShowList();
            ShowFigures();
        }

        private async void RemoveLink()
        {
            if (current == null || busy) return;
            var names = string.Join(", ", current.Entries.Select(e => e.Name));
            if (MessageBox.Show(T("این اشتراک حذف شود؟\n", "Remove this link?\n") + names, "Void Wire", MessageBoxButton.YesNo) != MessageBoxResult.Yes)
                return;
            if (IsUp()) await Run(() => Tunnel.Service.Remove(ConfigPath, true));
            File.Delete(ConfigPath);
            settings.Subscriptions.Remove(current);
            current = settings.Subscriptions.FirstOrDefault();
            chosen = current?.Entries.FirstOrDefault();
            Store.Save(settings);
            ShowList();
            ShowFigures();
        }
    }
}
