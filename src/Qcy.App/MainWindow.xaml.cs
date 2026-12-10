using System.Globalization;
using System.Runtime.InteropServices;
using System.Windows;
using System.Windows.Data;
using System.Windows.Interop;

namespace Qcy.App;

public partial class MainWindow : Window
{
    private readonly MainViewModel _viewModel;

    public MainWindow()
    {
        InitializeComponent();
        // Grow with content, but never past the screen; beyond that the content scrolls.
        MaxHeight = SystemParameters.WorkArea.Height - 24;
        _viewModel = new MainViewModel(Dispatcher);
        DataContext = _viewModel;
        SourceInitialized += (_, _) => StyleTitleBar();
        Closed += async (_, _) => await _viewModel.DisposeAsync();
    }

    /// <summary>Touch pickers open their menu on a normal click, under the button.</summary>
    private void Pick_Click(object sender, RoutedEventArgs e)
    {
        if (sender is System.Windows.Controls.Button { ContextMenu: { } menu } button)
        {
            menu.PlacementTarget = button;
            menu.IsOpen = true;
        }
    }

    /// <summary>Only a real user gesture sends a write; binding/coercion never does.</summary>
    private void PromptVolume_Commit(object sender, RoutedEventArgs e)
    {
        if (sender is System.Windows.Controls.Slider slider)
        {
            _viewModel.CommitPromptVolume(slider.Value);
        }
    }

    /// <summary>Dark title bar that blends into the window background, with rounded corners.</summary>
    private void StyleTitleBar()
    {
        var hwnd = new WindowInteropHelper(this).Handle;
        var dark = 1;
        DwmSetWindowAttribute(hwnd, 20, ref dark, sizeof(int));          // DWMWA_USE_IMMERSIVE_DARK_MODE
        var caption = 0x00141211;                                          // #111214 as COLORREF (BGR)
        DwmSetWindowAttribute(hwnd, 35, ref caption, sizeof(int));        // DWMWA_CAPTION_COLOR
        var round = 2;
        DwmSetWindowAttribute(hwnd, 33, ref round, sizeof(int));          // DWMWA_WINDOW_CORNER_PREFERENCE
    }

    [DllImport("dwmapi.dll")]
    private static extern int DwmSetWindowAttribute(IntPtr hwnd, int attribute, ref int value, int size);
}

/// <summary>True only when every bound value is true.</summary>
public sealed class AllTrue : IMultiValueConverter
{
    public static readonly AllTrue Instance = new();

    public object Convert(object[] values, Type targetType, object parameter, CultureInfo culture) =>
        values.All(value => value is true);

    public object[] ConvertBack(object value, Type[] targetTypes, object parameter, CultureInfo culture) =>
        throw new NotSupportedException();
}
