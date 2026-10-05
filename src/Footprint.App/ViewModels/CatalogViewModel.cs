using System.Collections.ObjectModel;
using System.ComponentModel;
using System.Windows.Data;
using CommunityToolkit.Mvvm.ComponentModel;
using CommunityToolkit.Mvvm.Input;
using Footprint.Core;

namespace Footprint.App.ViewModels;

public sealed partial class CatalogViewModel : ObservableObject
{
    private readonly AppServices _services;

    public CatalogViewModel(AppServices services)
    {
        _services = services;
        EntriesView = CollectionViewSource.GetDefaultView(Entries);
        EntriesView.Filter = o => o is CatalogEntry e && Matches(e);
        EntriesView.GroupDescriptions.Add(new PropertyGroupDescription(nameof(CatalogEntry.Section)));
    }

    public ObservableCollection<CatalogEntry> Entries { get; } = [];
    public ObservableCollection<string> Sections { get; } = ["All sections"];
    public ICollectionView EntriesView { get; }

    [ObservableProperty] private string _query = "";
    [ObservableProperty] private string _section = "All sections";
    [ObservableProperty] private bool _maintainedOnly;
    [ObservableProperty] private bool _integratedOnly;
    [ObservableProperty] private bool _isBusy;
    [ObservableProperty] private string _summary = "";

    partial void OnQueryChanged(string value) => EntriesView.Refresh();
    partial void OnSectionChanged(string value) => EntriesView.Refresh();
    partial void OnMaintainedOnlyChanged(bool value) => EntriesView.Refresh();
    partial void OnIntegratedOnlyChanged(bool value) => EntriesView.Refresh();

    private bool Matches(CatalogEntry e) =>
        (Section == "All sections" || e.Section == Section) &&
        (!MaintainedOnly || e.Maintained) &&
        (!IntegratedOnly || e.IsIntegrated) &&
        (string.IsNullOrWhiteSpace(Query) ||
         $"{e.Name} {e.Summary} {string.Join(" ", e.Details)}".Contains(Query, StringComparison.OrdinalIgnoreCase));

    public Task InitializeAsync() => LoadAsync(refresh: false);

    [RelayCommand]
    private Task RefreshAsync() => LoadAsync(refresh: true);

    private async Task LoadAsync(bool refresh)
    {
        IsBusy = true;
        try
        {
            var entries = await Task.Run(() => Catalog.LoadAsync(_services.Store, _services.Registry, refresh));
            Entries.Clear();
            foreach (var e in entries) Entries.Add(e);
            Sections.Clear();
            Sections.Add("All sections");
            foreach (var s in entries.Select(e => e.Section).Distinct()) Sections.Add(s);
            Section = "All sections";
            var tools = entries.Where(e => e.Section == "Open source tools").ToList();
            Summary = $"{entries.Count} entries · {tools.Count(t => t.IsIntegrated)} of {tools.Count} open-source tools built into Footprint";
        }
        catch (Exception ex)
        {
            Summary = "Could not load the catalog: " + ex.Message;
        }
        finally
        {
            IsBusy = false;
        }
    }

    [RelayCommand]
    private static void Open(string url) => Shell.OpenUrl(url);
}
