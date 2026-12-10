using Microsoft.UI;
using Microsoft.UI.Windowing;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Controls.Primitives;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;

namespace Qcy.WinUI;

/// <summary>
/// The page mirrors <see cref="MainViewModel"/> in <see cref="Render"/>. WinUI controls raise their change
/// events for programmatic updates too, so <see cref="_syncing"/> makes sure only user input sends writes.
/// </summary>
public sealed partial class MainWindow : Window
{
    private readonly MainViewModel _vm;
    private readonly Dictionary<byte, ComboBox> _touch = [];
    private readonly List<(ToggleSwitch Switch, Func<QcyStateView, bool?> Read)> _switches = [];
    private bool _syncing;

    public MainWindow()
    {
        InitializeComponent();
        SystemBackdrop = new MicaBackdrop();
        ExtendsContentIntoTitleBar = true;
        SetTitleBar(TitleBar);
        AppWindow.TitleBar.PreferredHeightOption = TitleBarHeightOption.Tall;
        var scale = GetDpiScale();
        AppWindow.Resize(new Windows.Graphics.SizeInt32((int)(980 * scale), (int)(760 * scale)));

        foreach (var (scene, label) in MainViewModel.Scenes)
        {
            SceneBar.Items.Add(new SelectorBarItem { Text = label, Tag = scene });
        }

        AddTouch(0x01, 1, 1);
        AddTouch(0x02, 1, 2);
        AddTouch(0x03, 2, 1);
        AddTouch(0x04, 2, 2);
        AddTouch(0x05, 3, 1);
        AddTouch(0x06, 3, 2);

        AddSwitch("Game mode", null, s => s.State?.GameModeEnabled, on => _vm!.SetGameMode(on));
        AddSwitch("Wear detection", null, s => s.State?.WearDetectionEnabled, on => _vm!.SetWearDetection(on));
        AddSwitch("Sleep mode", "Disables touch controls", s => s.State?.SleepModeEnabled, on => _vm!.SetSleepMode(on));
        AddSwitch("Multipoint", "Restarts the buds", s => s.State?.MultipointEnabled, on => _vm!.SetMultipoint(on));
        AddSwitch("LDAC", "Restarts the buds", s => s.State?.LdacEnabled, on => _vm!.SetLdac(on), last: true);

        // Sliders write once, when the user lets go (pointer or keyboard), never while dragging.
        LevelSlider.AddHandler(UIElement.PointerReleasedEvent, new PointerEventHandler((_, _) => CommitLevel()), true);
        LevelSlider.KeyUp += (_, _) => CommitLevel();
        VolumeSlider.AddHandler(UIElement.PointerReleasedEvent, new PointerEventHandler((_, _) => CommitVolume()), true);
        VolumeSlider.KeyUp += (_, _) => CommitVolume();

        _vm = new MainViewModel(DispatcherQueue);
        _vm.PropertyChanged += (_, _) => Render();
        Closed += async (_, _) => await _vm.DisposeAsync();
        Render();
    }

    private double GetDpiScale() => NativeMethods.GetDpiForWindow(WinRT.Interop.WindowNative.GetWindowHandle(this)) / 96.0;

    // ── Building ─────────────────────────────────────────────────────────
    private void AddTouch(byte key, int row, int column)
    {
        var box = new ComboBox { HorizontalAlignment = HorizontalAlignment.Stretch, Tag = key };
        foreach (var (label, _) in MainViewModel.TouchActions)
        {
            box.Items.Add(label);
        }

        box.SelectionChanged += (_, _) =>
        {
            if (_syncing || box.SelectedIndex < 0)
            {
                return;
            }

            _vm.SetTouch(key, MainViewModel.TouchActions[box.SelectedIndex].Action);
        };
        Grid.SetRow(box, row);
        Grid.SetColumn(box, column);
        TouchGrid.Children.Add(box);
        _touch[key] = box;
    }

    private void AddSwitch(string title, string? hint, Func<QcyStateView, bool?> read, Action<bool> write, bool last = false)
    {
        var text = new StackPanel { VerticalAlignment = VerticalAlignment.Center };
        text.Children.Add(new TextBlock { Text = title, Style = (Style)Application.Current.Resources["BodyTextBlockStyle"] });
        if (hint is not null)
        {
            text.Children.Add(new TextBlock { Text = hint, Style = (Style)Application.Current.Resources["LabelStyle"] });
        }

        var toggle = new ToggleSwitch { OnContent = "", OffContent = "", MinWidth = 0, HorizontalAlignment = HorizontalAlignment.Right };
        toggle.Toggled += (_, _) =>
        {
            if (!_syncing)
            {
                write(toggle.IsOn);
            }
        };

        var row = new Grid { MinHeight = 52 };
        row.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        row.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        row.Children.Add(text);
        Grid.SetColumn(toggle, 1);
        row.Children.Add(toggle);
        SettingsList.Children.Add(row);
        if (!last)
        {
            SettingsList.Children.Add(new Border
            {
                Height = 1,
                Background = (Brush)Application.Current.Resources["DividerStrokeColorDefaultBrush"],
            });
        }

        _switches.Add((toggle, read));
    }

    // ── Rendering ────────────────────────────────────────────────────────
    private void Render()
    {
        _syncing = true;
        try
        {
            var view = new QcyStateView(_vm.State);
            var state = _vm.State;
            var enabled = _vm.CanControl;

            NameText.Text = _vm.DeviceName;
            var show = _vm.ShowDevice ? Visibility.Visible : Visibility.Collapsed;
            LeftColumn.Visibility = show;
            RightColumn.Visibility = show;
            AnywhereSwitch.IsOn = _vm.ControlAnywhere;
            StatusText.Text = _vm.Status;
            StatusDot.Fill = (Brush)Application.Current.Resources[
                _vm.IsConnected ? "AccentFillColorDefaultBrush" : "TextFillColorDisabledBrush"];
            RefreshButton.IsEnabled = enabled;

            Battery(LeftText, LeftBar, state?.Battery.Left, state?.Battery.LeftCharging == true);
            Battery(RightText, RightBar, state?.Battery.Right, state?.Battery.RightCharging == true);
            Battery(CaseText, CaseBar, state?.Battery.Case, state?.Battery.CaseCharging == true);

            // Noise control
            ModeBar.IsEnabled = enabled;
            ModeBar.SelectedItem = ModeBar.Items.FirstOrDefault(i => Convert.ToByte(i.Tag) == _vm.NoiseMode);
            SceneArea.Visibility = _vm.NoiseMode == MainViewModel.ModeAnc ? Visibility.Visible : Visibility.Collapsed;
            SceneBar.IsEnabled = enabled;
            SceneBar.SelectedItem = SceneBar.Items.FirstOrDefault(i => (byte)i.Tag == _vm.Scene);
            var steps = _vm.LevelCount;
            LevelArea.Visibility = steps > 0 ? Visibility.Visible : Visibility.Collapsed;
            if (steps > 0)
            {
                LevelSlider.Maximum = steps;
                LevelSlider.Value = _vm.Level + 1;
                LevelText.Text = $"{_vm.Level + 1} / {steps}";
            }

            LevelSlider.IsEnabled = enabled;

            // Prompt volume
            var max = state?.PromptVolumeMaximum ?? 15;
            VolumeSlider.Maximum = max;
            VolumeSlider.Value = state?.PromptVolume ?? 0;
            VolumeSlider.IsEnabled = enabled && state?.PromptVolume is not null;
            VolumeText.Text = state?.PromptVolume is { } volume ? $"{volume} / {max}" : "";

            // Touch
            foreach (var (key, box) in _touch)
            {
                var action = _vm.TouchAction(key);
                box.SelectedIndex = action is { } a ? Array.FindIndex(MainViewModel.TouchActions, t => t.Action == a) : -1;
                box.PlaceholderText = action is { } unknown && box.SelectedIndex < 0 ? $"Action {unknown:X2}" : "—";
                box.IsEnabled = enabled && action is not null;
            }

            foreach (var (toggle, read) in _switches)
            {
                var value = read(view);
                toggle.IsOn = value == true;
                toggle.IsEnabled = enabled && value is not null;
            }

            MessageBar.Message = _vm.Message;
            MessageBar.IsOpen = _vm.Message.Length > 0;
            FirmwareText.Text = _vm.Firmware;
        }
        finally
        {
            _syncing = false;
        }
    }

    private static void Battery(TextBlock text, ProgressBar bar, byte? level, bool charging)
    {
        text.Text = level is { } v ? (charging ? $"{v}% ⚡" : $"{v}%") : "—";
        bar.Value = level ?? 0;
        bar.Foreground = level is < 20
            ? (Brush)Application.Current.Resources["LowBatteryBrush"]
            : (Brush)Application.Current.Resources["AccentFillColorDefaultBrush"];
    }

    // ── User input ───────────────────────────────────────────────────────
    private void ModeBar_SelectionChanged(SelectorBar sender, SelectorBarSelectionChangedEventArgs args)
    {
        if (!_syncing && sender.SelectedItem is { } item && Convert.ToByte(item.Tag) != _vm.NoiseMode)
        {
            _vm.SetNoiseMode(Convert.ToByte(item.Tag));
        }
    }

    private void SceneBar_SelectionChanged(SelectorBar sender, SelectorBarSelectionChangedEventArgs args)
    {
        if (!_syncing && sender.SelectedItem is { } item && (byte)item.Tag != _vm.Scene)
        {
            _vm.SetScene((byte)item.Tag);
        }
    }

    private void LevelSlider_ValueChanged(object sender, RangeBaseValueChangedEventArgs e)
    {
        if (!_syncing && _vm is not null)
        {
            LevelText.Text = $"{(int)e.NewValue} / {_vm.LevelCount}";
        }
    }

    private void CommitLevel()
    {
        var level = (byte)(LevelSlider.Value - 1);
        if (_vm.LevelCount > 0 && level != _vm.Level)
        {
            _vm.SetLevel(level);
        }
    }

    private void VolumeSlider_ValueChanged(object sender, RangeBaseValueChangedEventArgs e)
    {
        if (!_syncing && _vm is not null)
        {
            VolumeText.Text = $"{(int)e.NewValue} / {(int)VolumeSlider.Maximum}";
        }
    }

    private void CommitVolume() => _vm.SetPromptVolume(VolumeSlider.Value);

    private void AnywhereSwitch_Toggled(object sender, RoutedEventArgs e)
    {
        if (!_syncing)
        {
            _vm.SetControlAnywhere(AnywhereSwitch.IsOn);
        }
    }

    private void Refresh_Click(object sender, RoutedEventArgs e) => _vm.Refresh();

    private void MessageBar_Closed(InfoBar sender, InfoBarClosedEventArgs args) => _vm.ClearMessage();
}

/// <summary>Lets switch rows read optional state without null checks at every call site.</summary>
public readonly record struct QcyStateView(Qcy.Core.Device.QcyDeviceState? State);

internal static partial class NativeMethods
{
    [System.Runtime.InteropServices.LibraryImport("user32.dll")]
    internal static partial uint GetDpiForWindow(nint hwnd);
}
