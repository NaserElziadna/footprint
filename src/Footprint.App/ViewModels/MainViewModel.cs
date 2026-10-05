using CommunityToolkit.Mvvm.ComponentModel;

namespace Footprint.App.ViewModels;

public sealed partial class MainViewModel : ObservableObject
{
    public MainViewModel(AppServices services)
    {
        Search = new SearchViewModel(services);
        Catalog = new CatalogViewModel(services);
        Engines = new EnginesViewModel(services);
        History = new HistoryViewModel(services);
        Settings = new SettingsViewModel(services);

        Search.SearchFinished += History.Record;
        History.OpenRequested += report =>
        {
            Search.Load(report);
            SelectedTab = 0;
        };
    }

    public SearchViewModel Search { get; }
    public CatalogViewModel Catalog { get; }
    public EnginesViewModel Engines { get; }
    public HistoryViewModel History { get; }
    public SettingsViewModel Settings { get; }

    [ObservableProperty] private int _selectedTab;

    public async Task InitializeAsync()
    {
        await History.ReloadAsync();
        await Task.WhenAll(Search.InitializeAsync(), Catalog.InitializeAsync());
        await Engines.InitializeAsync();
    }
}
