# Find settings and narrow lists

- **Find a settings section:** Open Settings and choose **Find a settings section**. Search for a setting name or term such as `API key`, `cost basis`, or `Import exchange exports`, then choose the matching section. Search looks only at labels and keywords. It does not read keys or run actions. Theme is at the top of the main Settings screen.
- **Clear History filters:** Open **Settings › Devices & Data › Full Transaction History** or **Portfolio › Transaction history**. History is also available from Accounts and from **Transactions › Open in History** on a tracked coin. When a filter is active, **Clear filters** clears the search and the type, account, status, network, and asset filters. It returns to the first page without changing your selected portfolio or your records. **Clear asset** removes just the asset filter.
- **Filter Favorites:** In **Main › Favorites**, choose **Filter favorites** once you have a favorite in the list. Type part of its name or symbol. Matching ignores letter case, and the count shows how many favorites match. The filter stays open when you view a coin and go back. **Clear** or **Hide filter** brings back the full list without changing which coins you starred. This is separate from the coin search in Main's header.

These controls do not send what you type to providers or request new market data or transaction history. Favorites filters the rows already available on Main, including saved rows when market data is off. Normal refresh and image loading still follow your existing provider settings.

## Larger text

See the [before-and-after comparison](sprint-ui.png) of Saved prices and Portfolio at 390 × 844 with 1.5× text, and how [Coin details reflows its tabs](sprint-coin-tabs.png) at the same size. Captures show the actual shared Compose screens with synthetic data, not a drawing or a device screenshot.

## Focused checks

After the [build setup](../../README.md#build-and-run), run the desktop Compose regressions. This example uses Xvfb on headless Linux:

```sh
SKIKO_RENDER_API=SOFTWARE xvfb-run -a ./gradlew -Pvalroot.signing=unsigned :sharedUi:jvmTest \
  --tests '*SettingsSearch*Test' \
  --tests '*ActivityUiTest.clearFiltersRestoresActivityAfterAnEmptySearch' \
  --tests '*MarketDiscoveryTest.favoritesFilterWorksWithSavedPricesAndDoesNotChangeSavedFavorites'
```

For a manual check on a desktop with a display, run `./gradlew :desktopApp:run --args='--demo'`. The demo uses a temporary ledger. Search for `backup` in Settings, try a no-match History query and clear it, then star a saved coin on Main and try filtering it out and bringing it back. Leave market data off to check that the filter works with saved prices.
