using System.Collections.ObjectModel;
using CommunityToolkit.Mvvm.ComponentModel;
using CommunityToolkit.Mvvm.Input;
using Footprint.Core.Engines;

namespace Footprint.App.ViewModels;

public sealed partial class EngineRow(EngineInfo info) : ObservableObject
{
    public EngineInfo Info { get; } = info;
    public string Kind => Info.DefaultEnabled ? "default" : "opt-in";
    [ObservableProperty] private string _status = "…";
    [ObservableProperty] private int _sites;
    [ObservableProperty] private string _updated = "";
}

public sealed partial class EnginesViewModel : ObservableObject
{
    private readonly AppServices services;

    public EnginesViewModel(AppServices services)
    {
        this.services = services;
        foreach (var e in services.Registry.Engines) Engines.Add(new EngineRow(e.Info));
    }

    public ObservableCollection<EngineRow> Engines { get; } = [];

    [ObservableProperty] private bool _isBusy;
    [ObservableProperty] private string _summary = "";

    public Task InitializeAsync() => LoadCountsAsync();

    private async Task LoadCountsAsync()
    {
        var total = 0;
        foreach (var row in Engines)
        {
            var engine = services.Registry.Get(row.Info.Id)!;
            try
            {
                var sites = await Task.Run(() => engine.LoadAsync(services.Store));
                row.Sites = sites.Count;
                total += sites.Count;
                row.Status = "Ready";
                if (engine is DatasetEngine d && services.Store.LastUpdated(d.Source) is { } when)
                    row.Updated = when.ToLocalTime().ToString("g");
                else
                    row.Updated = "built in";
            }
            catch (Exception ex)
            {
                row.Status = "Unavailable: " + ex.Message;
            }
        }
        Summary = $"{Engines.Count} engines · {total:N0} site checks";
    }

    [RelayCommand]
    private async Task UpdateAllAsync()
    {
        IsBusy = true;
        try
        {
            foreach (var engine in services.Registry.Engines.OfType<DatasetEngine>())
            {
                var row = Engines.FirstOrDefault(r => r.Info.Id == engine.Info.Id);
                if (row is null) continue;
                row.Status = "Downloading…";
                try
                {
                    await Task.Run(() => services.Store.GetAsync(engine.Source, force: true));
                    engine.Invalidate();
                }
                catch (Exception ex)
                {
                    row.Status = "Update failed: " + ex.Message;
                }
            }
            await LoadCountsAsync();
        }
        finally
        {
            IsBusy = false;
        }
    }

    [RelayCommand]
    private static void Open(string url) => Shell.OpenUrl(url);
}
