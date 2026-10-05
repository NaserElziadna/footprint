using System.Collections.ObjectModel;
using System.IO;
using CommunityToolkit.Mvvm.ComponentModel;
using CommunityToolkit.Mvvm.Input;
using Footprint.Core;

namespace Footprint.App.ViewModels;

public sealed partial class HistoryViewModel(AppServices services) : ObservableObject
{
    public ObservableCollection<HistoryStore.Entry> Entries { get; } = [];

    public event Action<SearchReport>? OpenRequested;

    public async Task ReloadAsync()
    {
        var entries = await Task.Run(services.History.List);
        Entries.Clear();
        foreach (var e in entries) Entries.Add(e);
    }

    public async void Record(SearchReport report)
    {
        try
        {
            var path = await Task.Run(() => services.History.Save(report));
            if (HistoryStore.Describe(path) is { } entry) Entries.Insert(0, entry);
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
        {
            // History is a convenience; a failed save must not interrupt the user.
        }
    }

    [RelayCommand]
    private async Task OpenAsync(HistoryStore.Entry entry)
    {
        if (await Task.Run(() => services.History.Load(entry.Path)) is { } report) OpenRequested?.Invoke(report);
    }

    [RelayCommand]
    private void Delete(HistoryStore.Entry entry)
    {
        services.History.Delete(entry.Path);
        Entries.Remove(entry);
    }
}
