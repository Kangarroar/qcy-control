using System;
using System.IO;
using Microsoft.UI.Xaml;

namespace Qcy.WinUI;

public partial class App : Application
{
    private Window? _window;

    public App()
    {
        UnhandledException += (_, e) => WriteCrash(e.Exception);
        InitializeComponent();
    }

    protected override void OnLaunched(LaunchActivatedEventArgs args)
    {
        try
        {
            _window = new MainWindow();
            _window.Activate();
        }
        catch (Exception ex)
        {
            WriteCrash(ex);
            throw;
        }
    }

    private static void WriteCrash(Exception ex)
    {
        try
        {
            var dir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "QcyControl");
            Directory.CreateDirectory(dir);
            File.WriteAllText(Path.Combine(dir, "crash.txt"), $"{DateTime.Now:O}\n{ex}");
        }
        catch
        {
        }
    }
}
