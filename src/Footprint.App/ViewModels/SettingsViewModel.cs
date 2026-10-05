using System.IO;
using CommunityToolkit.Mvvm.ComponentModel;
using CommunityToolkit.Mvvm.Input;

namespace Footprint.App.ViewModels;

public sealed partial class SettingsViewModel : ObservableObject
{
    private readonly AppServices _services;

    public SettingsViewModel(AppServices services)
    {
        _services = services;
        var s = services.Settings;
        _timeoutSeconds = s.TimeoutSeconds;
        _concurrency = s.Concurrency;
        _proxy = s.Proxy ?? "";
        _verifyWithControl = s.VerifyWithControl;
        _dataMaxAgeHours = s.DataMaxAgeHours;
        _maxSitesPerEngine = s.MaxSitesPerEngine;
    }

    [ObservableProperty] private double _timeoutSeconds;
    [ObservableProperty] private int _concurrency;
    [ObservableProperty] private string _proxy;
    [ObservableProperty] private bool _verifyWithControl;
    [ObservableProperty] private double _dataMaxAgeHours;
    [ObservableProperty] private int _maxSitesPerEngine;
    [ObservableProperty] private string _message = "";

    public string DataDirectory => _services.Settings.DataDirectory;

    [RelayCommand]
    private void Save()
    {
        var s = _services.Settings;
        s.TimeoutSeconds = Math.Clamp(TimeoutSeconds, 2, 120);
        s.Concurrency = Math.Clamp(Concurrency, 1, 200);
        s.Proxy = string.IsNullOrWhiteSpace(Proxy) ? null : Proxy.Trim();
        s.VerifyWithControl = VerifyWithControl;
        s.DataMaxAgeHours = Math.Clamp(DataMaxAgeHours, 1, 24 * 365);
        s.MaxSitesPerEngine = Math.Max(0, MaxSitesPerEngine);
        try
        {
            s.Save();
            Message = "Saved. New searches use these settings (a proxy change reaches database downloads after a restart).";
        }
        catch (IOException ex)
        {
            Message = "Could not save: " + ex.Message;
        }
    }

    [RelayCommand]
    private void OpenDataFolder()
    {
        Directory.CreateDirectory(DataDirectory);
        Shell.OpenUrl(DataDirectory);
    }
}
