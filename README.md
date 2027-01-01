# NsTut Economy

![Minecraft](https://img.shields.io/badge/Minecraft-multi--version-brightgreen)
![Loaders](https://img.shields.io/badge/loaders-Fabric%20%7C%20Forge%20%7C%20NeoForge-orange)
![License](https://img.shields.io/badge/License-MIT-green)

A modern multi-loader order-book economy for Minecraft, with physical item and fluid storage, automated order matching, portfolio tracking, and a full in-game market terminal.

![Market grid with 61 active products, including Quartzite Cobble, Hydrochloric Acid and LV Electric Pistons](docs/screenshots/market.png)

*On the TerraFirmaGreg server, 61 of 427 products had open orders when these screenshots were taken. Choose **Active** to see what you can trade now or **All** to include past trades. Shown in Economy 0.0.21 on Forge 1.20.1.*

## Dependency

The client UI requires [OpenUI MC](https://github.com/UpperMoon0/OpenUI-MC) 0.0.20 or newer, which must be installed alongside Economy. Economy owns the market-specific screens and logic; reusable layout, widget, rendering, scrolling, and animation primitives live in OpenUI MC. Use the dependency version declared by the Economy jar or its release page.

## Supported targets

| Minecraft | Loader | Runtime Java | Module / artifact |
| :--- | :--- | ---: | :--- |
| 1.20.1 | Fabric | 17 | `fabric-1.20.1` / `economy-fabric-1.20.1` |
| 1.20.1 | Forge | 17 | `forge-1.20.1` / `economy-forge-1.20.1` |
| 1.21.1 | Fabric | 21 | `fabric-1.21.1` / `economy-fabric-1.21.1` |
| 1.21.1 | NeoForge | 21 | `neoforge-1.21.1` / `economy-neoforge-1.21.1` |
| 26.1.2 | NeoForge | 25 | `neoforge-26.1.2` / `economy-neoforge-26.1.2` |

Install the file matching both your Minecraft version and loader. A jar built for one target is not a cross-loader/cross-version artifact.

---

## Key Features

### Unified Item and Fluid Market

- Trade both item and fluid commodities through the same market, order book, history, and server-order systems.
- Fluid quantities are consistently displayed in millibuckets (`mB`), including compact values such as `1k mB` and `128k mB`.
- Sell orders reserve their goods when created. Item orders draw from eligible Vaults, while fluid orders draw from eligible Tanks.
- Buy orders verify that the buyer has enough compatible destination space before a trade completes.
- Cancelling a sell order restores its remaining reserved items or fluids to the owner's storage network.
- Only canonical, container-compatible fluid variants are listed; flowing variants are excluded.
- Item commodities are variant-aware: metadata/component-bearing stacks such as enchanted books, named items, or damaged tools can trade as distinct exact products while plain stacks retain base-item matching.
- Previously traded exact item variants remain resolvable from persisted market history, so another player can open their details or place a new buy order even when no active order or matching Vault stack remains.

![Hydrochloric Acid price chart showing a drop from 1,000 to 600 coins and two open sell orders](docs/screenshots/price-history.png)

*Select a product to compare its price history with your open orders. Here, the price of Hydrochloric Acid fell 40%.*

### Market Terminal UI

- Open the terminal by right-clicking a Market block. Use `/economy balance` to check your personal balance.
- Browse active and previously traded commodities without filling the catalog with products that have never had market activity.
- Browse defaults to **Active**, showing products with at least one order. Switch Activity to **All** to include previously traded products with no current orders.
- The exact-variant picker places **Status** first: **Active** (default), **Inactive** (no orders), or **All**. Browse filters which products appear, while the picker retains every variant of each visible product, including inactive siblings. Status works together with metadata search, metadata filters, and sorting; select Inactive or All to open an inactive variant and create an order.
- Filter Browse by activity and product type, and filter Active Orders and Trade History by order/trade and product type.
- Browse, Active Orders, and Trade History remember their filters and sorting when the market is reopened, including after a client restart. Browse activity defaults to **Active** until changed. These choices are saved alongside layout and theme in `config/economy-client.properties`. The product-specific variant picker starts fresh for each product.
- Compact two-line controls keep `Activity`, `Order`/`Trade`, `Product`, and `Sort` filters on one row.
- Browse defaults to a compact grid view, with a persistent Grid/Rows toggle saved in the client configuration.
- Row view keeps the order count right-aligned; grid view places it below the price for compact cards.
- Long order-book entries use a clipped ping-pong marquee, moving the coin icon and text together without overflowing the viewport.
- Product details, charts, active orders, history, portfolio holdings, and container statistics all understand fluid commodities.
- Interactive price and portfolio charts include history scrolling, timestamp tooltips, and a `▶ LIVE` action.
- Large money, item, fluid, order, and container counts share compact `k`, `m`, `b`, and `t` formatting.

![New Order form with Buy Order selected for 1,000 mB of Hydrochloric Acid at a price of 600 coins](docs/screenshots/buy-order.png)

*Choose **Buy Order** and enter the quantity and price. This example shows a draft for 1,000 mB of fluid before submission.*

### Vaults, Tanks, and Container Overview

#### Vault

- A 54-slot physical item store connected to the owner's market account.
- Uses a compact custom 18×3 inventory screen.
- Supports three market modes:
  - `BOTH`: supplies sell orders and receives purchases.
  - `INPUT ONLY`: supplies sell orders but does not receive purchases.
  - `OUTPUT ONLY`: receives purchases but does not supply sell orders.

#### Fluid Tank

- Stores one compatible fluid with server-configurable internal capacity (`tankCapacity`, default `128,000 mB`) in `config/economy-storage.properties`.
- Uses distinct **Input** and **Output** container slots. Filled/empty compatible containers are consumed from Input and their result containers accumulate in Output; stackable modded containers are processed as a batch while Output has room.
- Exposes the loader's standard fluid API for compatible pipes and automation.
- Uses a centered custom screen with a tiled/cropped fluid texture, explicit Input/Output slots, and a single `current / maximum` amount display.
- Long fluid names, amounts, percentage labels, and subtitles scroll within their own text area. The Input/Output labels identify container slots without an extra transfer instruction line.
- Renders its fluid on the Tank's front face using the fluid's true texture proportions.
- Supports the same `BOTH`, `INPUT ONLY`, and `OUTPUT ONLY` market behavior as Vaults.
- Storage modes govern market supply and delivery; direct inventory and fluid automation remains available independently.
- Vaults expose item insertion/extraction and Tanks expose fluid filling/draining on every face through the loader's standard automation API, including compatible GregTech pipes and machine auto I/O. Vaults also support sided inventory automation such as hoppers.
- Tanks store base fluids only. Automation rejects NBT/component-bearing fluid variants rather than discarding their metadata.
- Item and fluid logistics are always enabled on every face for both new and existing storage. There is no automation toggle; the old `allowExternalAutomation` setting is removed automatically. Compatibility uses the standard Forge capabilities, NeoForge capabilities/transfer API, Fabric Transfer API, and vanilla sided inventory interfaces, so logistics mods using those APIs can connect without a GregTech-specific adapter.
- Includes its block/item model, texture, recipe, loot table, mining tags, and creative-tab entry.

#### Purchase filters and usage priority

- Open a Vault or Tank and choose **Routing**. Search by item/fluid name or ID and choose a dropdown result to add it. The filter list stays below search; **Remove** deletes an entry. **Whitelist** accepts listed purchases; **Blacklist** rejects them. Switching filter mode preserves the list, and both are saved separately from Input/Output mode. Up to 32 entries are supported; item filters include every variant. An empty list accepts all goods in either filter mode.
- Purchase filters apply in `BOTH` and `OUTPUT ONLY` modes. In `INPUT ONLY`, the filter stays saved for later. Filters and priority survive mode changes and world reloads; existing containers default to unrestricted purchases and priority `0`.
- Set priority from `-9999` to `9999`. Higher numbers are used first for both purchase delivery and sell-order supply. Full or incompatible receivers are skipped and goods overflow to the next eligible container. Equal priorities use dimension ID, then X/Y/Z coordinates in ascending order.
- To keep a bought product in dedicated storage, whitelist it there and blacklist it on other catch-all receivers. An empty filter list remains a catch-all fallback.
- Settings require the storage owner's administration permission, including team administration. Filters affect market purchases; manual transfers and pipes retain their existing behavior. Cancellation/recovery returns already-owned escrow regardless of the current purchase filter or mode.

#### Containers Tab

- The former `Vaults` tab is now `Containers`.
- Shows registered Vaults and Tanks together, including location, mode, capacity, stored item/fluid totals, and current contents. Ownership and I/O mode are clickable state chips (`? Personal/Team`, `? Both/Input Only/Output Only`) rather than action-verb buttons.

![Portfolio showing net worth over time, liquid cash, and the value of stored fluids and LV Conveyor Modules](docs/screenshots/portfolio.png)

*Open **Portfolio** to see how much of your net worth is in cash and how much is in storage. The list shows each holding’s quantity and value.*

### Optional Team Wallets

- Economy has typed `PLAYER`, `TEAM`, `SERVER`, and `TAX` principals, so shared wallets cannot collide with player UUIDs.
- FTB Teams is an optional provider rather than a hard dependency; only party teams map to shared Economy accounts.
- Team economy is enabled by default when FTB Teams is installed; set `enabled=false` in `config/economy-team.properties` to disable it. Without FTB Teams, personal economy works normally.
- The Market balance badge is an account switcher. Players can select Personal or an authorized Team account without commands; the selection controls the money, proceeds, and storage used by new orders.
- The **Team Treasury** Market tab shows balances/role and accepts Personal -> Team deposits. Ordinary Team -> Personal withdrawal does not exist; authorized direct Team payouts to other players use **Pay Player**.
- Default permissions deliberately separate ordinary market activity from administration: MEMBER can view/deposit, OFFICER can place team market orders, and OWNER is required for direct Team payouts to other players, Team storage reassignment, or Vault/Tank market I/O changes.
- Vaults and Tanks can be owned by either a `PLAYER` or `TEAM` account. Team orders use Team-owned Vaults/Tanks, while Personal orders use Personal storage.
- The Containers tab shows storage ownership and lets an authorized team owner assign a Personal Vault/Tank to the current team or return Team storage to themselves.
- New-order and confirmation views show the exact account and storage identity that will be used. Existing orders retain the identity they were created with when the account switcher changes.
- Same-principal self-trades are blocked and team membership/rank is revalidated before protected actions. Team deletion freezes the final member snapshot, closes/recovers outstanding orders first, then splits remaining cash equally across that snapshot. Team-owned Vault/Tank blocks pass to the last recorded owner for physical custody after cash settlement.

See [Team Economy](docs/TEAM_ECONOMY.md) for account semantics, modes, permissions, and integration guidance.

### Currency Feedback

- Market rows and terminal balances use the actual Coin item texture.
- Economy command responses use a custom inline coin glyph instead of a generic text symbol.
- Payments and matched orders provide formatted chat notifications and the custom “Ka-Ching” sound.

---

## Commands

| Command | Permission | Description |
| :--- | :--- | :--- |
| `/economy balance` | Player | Legacy shorthand for your Personal balance |
| `/economy balance <personal|team> [player]` | Player / OP for other player | View an explicit Personal or current-Team principal balance |
| `/economy pay <player> <amount>` | Player | Legacy Personal-payment shorthand |
| `/economy pay personal <player> <amount>` | Player | Pay from your Personal account |
| `/economy pay team <player> <amount>` | Player | Pay from your current Team account; requires payout permission and rejects self-payment |
| `/economy team [balance]` | Player | View Personal/Team balances, current role, and Market wallet selection |
| `/economy team deposit <amount>` | Player | Move personal funds into the current party wallet (default MEMBER+) |
| `/economy team pay <player> <amount>` | Player | Pay another player from the party wallet (default OWNER+); self-payment is rejected |
| `/economy team use <personal|team|default>` | Player | Choose the wallet used by new market actions, or return to mode-driven default |
| `/economy serverorder buy <commodity> <qty> <price>` | OP Level 2 | Create a server buy order for an item or fluid |
| `/economy serverorder sell <commodity> <qty> <price>` | OP Level 2 | Create a server sell order for an item or fluid |
| `/economy serverorder list` | OP Level 2 | List active server orders and their IDs |
| `/economy serverorder remove <order-id>` | OP Level 2 | Remove a server order by ID; active IDs are tab-completed |
| `/economy give <player> <amount>` | OP Level 2 | Legacy Personal-account admin shorthand |
| `/economy give <personal|team> <player> <amount>` | OP Level 2 | Add funds to the explicit Personal or current-Team principal |
| `/economy take <player> <amount>` | OP Level 2 | Legacy Personal-account admin shorthand |
| `/economy take <personal|team> <player> <amount>` | OP Level 2 | Remove funds from the explicit Personal or current-Team principal |
| `/economy set <player> <amount>` | OP Level 2 | Legacy Personal-account admin shorthand |
| `/economy set <personal|team> <player> <amount>` | OP Level 2 | Set the explicit Personal or current-Team principal balance |

New server-order creation responses include the order ID. If an order was created by mistake, run `/economy serverorder list`, then `/economy serverorder remove <order-id>`.

For fluid commodities, quantity is entered in `mB`. For example:

```text
/economy serverorder sell minecraft:water 16000 2
```

This creates a server sell order for `16k mB` of water at 2 coins per mB.

---

## Addon / Developer API

Economy exposes a supported addon API in the top-level `com.nstut.economy.api` package. Addons should enter through `EconomyApi` instead of depending on concrete managers, saved-data classes, blocks, menus, packets, or other implementation packages. `com.nstut.economy.api.internal` is explicitly not part of the supported addon surface.

The public API supports:

- typed player, team, server, and tax accounts with atomic transfers;
- namespaced transaction causes, public `TransactionContexts` factories, metadata, and loader-neutral account events;
- order creation/query/edit/cancel operations;
- immutable market/trade analytics;
- custom namespaced commodity types with versioned persistence codecs;
- pluggable durable storage providers and reservations;
- loader-neutral market events for order and trade integrations;
- optional team-economy providers, shared-wallet resolution, modes, and fresh role checks; addon providers take precedence over the built-in FTB Teams fallback.

Developer documentation:

- [Getting Started](docs/GETTING_STARTED.md) — dependency setup, runtime lifecycle, orders, market reads, events, and addon verification.
- [Extending Economy](docs/EXTENDING_ECONOMY.md) — custom transaction causes, commodities/codecs, storage providers, persistence rules, and compatibility guidance.
- [API Reference](docs/API_REFERENCE.md) — practical catalog of the supported public classes and methods.
- [Team Economy](docs/TEAM_ECONOMY.md) — typed accounts, shared wallets, modes, and FTB Teams behavior.

Economy currently defines loader-specific Maven publications but does not configure a public Maven repository. The Getting Started guide documents composite-build and Maven Local development until a public repository is officially available.

---

## Building and Testing

```bash
# JVM/unit/regression suites across supported version families
./gradlew testAllVersions

# Build every supported loader target
./gradlew buildAll

# Canonical real-server world/GameTest coverage
./gradlew :forge-1.20.1:runGameTestServer

# Real client/server join smoke for one target
python3 tools/live_join_test.py --target forge-1.20.1
```

`testAllVersions` is the fast JVM layer; it does not replace real-game validation. CI additionally runs the Forge 1.20.1 GameTest and a real client/server join for each supported loader target. On headless Linux, `tools/live_join_test.py` uses `xvfb-run` when `DISPLAY` is unset.

Each loader module writes its compiled JAR to its own `build/libs/` directory. The NeoForge 26.1.2 target runs on Java 25; CI drives Gradle with Java 21 and lets ModDevGradle provision the Java 25 toolchain for that target.

---

## License

Licensed under the [MIT License](LICENSE). Created by **NsTut**.

### OpenUI on clients and dedicated servers

OpenUI MC is required on clients only. Dedicated servers can run without it.
On Fabric, the client requirement is checked before client initialization; missing or
incompatible OpenUI versions produce an installation error before the UI loads.
Forge and NeoForge declare the dependency with `side="CLIENT"`.
