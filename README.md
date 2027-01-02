# uWorldGuard

World Guard... but out of this world.

Region protection for Paper and Folia. Claim an area, decide what's allowed inside it, and the
plugin enforces it. Over 180 flags, a GUI for people who don't like commands, and an API for
people who do.

> **Need help?** Join our support Discord: https://tricrotism.com/support

|               |                          |
|---------------|--------------------------|
| **Minecraft** | 1.21.11+                 |
| **Server**    | Paper (Folia-compatible) |
| **Java**      | 25 or newer              |
| **Needs**     | PacketEvents             |
| **Version**   | 1.2.4                    |

---

## For server owners

### Installing

1. Drop `uWorldGuard-1.2.4.jar` and [PacketEvents](https://modrinth.com/plugin/packetevents) into your `plugins/`
   folder. On 26.4, use PacketEvents 2.15 or newer.
2. Restart the server. **Not** `/reload`, because this plugin loads at startup.

That's it. There's no database to set up, and nothing is downloaded.

> **Java 25 is required.** If the server won't start and the log mentions `UnsupportedClassVersionError`,
> your Java is too old. Nothing else will fix it.

### Your first region in 60 seconds

```
/wg define spawn
```

...but first you need to select the area. Hold a **wooden axe** (the default wand), then:

- **Left-click** a block for corner 1
- **Right-click** a block for corner 2
- Run `/wg define spawn`

Now nobody but you can build there. To let a friend build too:

```
/wg addmember spawn Steve
```

To trust a whole permission group instead of one player, prefix it with `g:`:

```
/wg addmember spawn g:staff
```

That trusts anyone holding the `group.staff` permission, which is what Vault-backed permissions
plugins grant every member of a group. It only matches players who are online, since an offline
player has no permissions to check.

To change what's allowed, open the menu instead of memorising flag names:

```
/wg menu spawn
```

> If you have **WorldEdit** installed, uWorldGuard uses your WorldEdit selection instead and the
> wooden axe wand is ignored. You don't have to choose.

### How regions actually decide things

Three ideas, and everything else follows from them:

**Owners and members.** Owners can do everything in the region and manage it. Members can build.
Everyone else is an outsider. Outsiders are the ones flags usually restrict.

**Flags.** Each flag is one rule, such as `pvp`, `mob-spawning` or `chest-access`. Set it and the
plugin enforces it. Unset flags fall back to normal server behaviour.

**Priority.** Regions overlap. The one with the **highest priority** wins.
A `pvp deny` shop inside a `pvp allow` arena works if you give the shop a higher priority:

```
/wg priority shop 10
```

**Parents** let a region inherit its parent's flags, so you set a rule once and every child gets it:

```
/wg parent shop mall
```

**Overlaps and building.** Where claims overlap at the same priority, a player must be a member of every one of them
to build, as in WorldGuard. A parent defers to its child, so membership of the child is enough. Outside every claim,
a `__global__` region with owners or members lets only them build. An explicit `build` flag on `__global__` still
decides.

### Bypassing your own rules

Bypassing takes **both** halves, the node *and* the command:

1. Hold `uworldguard.bypass`. It is **off by default, including for operators**.
2. Run `/wg bypass` to arm it.

Holding the node on its own does nothing. A protection plugin that silently stops protecting against
whoever happens to hold a node is worse than one that makes you ask, so you stay an ordinary player
until you say otherwise.

```
/wg bypass
```

Bypass never survives a session. It turns itself off when you log out, and revoking the node takes
effect immediately even if the player is already armed.

To skip the command, also grant `uworldguard.bypass.auto`. Bypass is then armed each time the player joins, and
the `bypass-auto` message in `messages.yml` tells them so. `/wg bypass` still turns it off for the rest of the session.
The node is **off by default, including for operators**, and does nothing without `uworldguard.bypass`.

`join-location` still moves these players when they log in. Set `regions.bypass-join-location: true` in
`config.yml` to leave them where they logged out.

### Commands

Every command works as `/uworldguard`, `/uwg`, `/worldguard`, `/wg`, `/region`, `/regions`, or `/rg`. Use whichever you
like.

`/wg` on its own is the place to start: three commands to try first, then one clickable row per section.
`/wg help <section>` prints that section, `/wg help all` prints everything.

| Command                                                      | What it does                                                                |
|--------------------------------------------------------------|-----------------------------------------------------------------------------|
| `/wg`                                                        | Start here: sections, and the three commands worth knowing first            |
| `/wg help <section>`                                         | The commands in one section (`regions`, `flags`, `people`, …) or `all`      |
| `/wg define <id>`                                            | Create a region from your selection, a polygon if the selection is one      |
| `/wg define <id> cylinder <radiusX> <radiusZ> <minY> <maxY>` | Create a cylinder where you're standing                                     |
| `/wg define <id> sphere <radiusX> <radiusY> <radiusZ>`       | Create a sphere where you're standing                                       |
| `/wg define <id> polygon <minY> <maxY>`                      | Create a polygon from a WorldEdit selection, with a Y range of your own     |
| `/wg redefine <id> [shape] [...]`                            | Reshape a region, keeping its flags, members and priority                   |
| `/wg select <id>`                                            | Load a region's bounds back into your selection, ready to reshape           |
| `/wg remove <id>`                                            | Delete a region                                                             |
| `/wg list [page]`                                            | List regions in this world                                                  |
| `/wg here`                                                   | What region am I standing in?                                               |
| `/wg info [id] [-w world]`                                   | Show a region's owners, members, flags, priority (default: where you stand) |
| `/wg flags [id] [-w world]`                                  | List a region's flags, click one to edit it (default: where you stand)      |
| `/wg teleport <id>`                                          | Go to a region: its `teleport` flag, or above its centre                    |
| `/wg flag <id> <flag> [value]`                               | Set a flag (leave value blank to clear it, `-g` to limit who it applies to) |
| `/wg priority <id> <priority>`                               | Set which region wins when they overlap                                     |
| `/wg priority <a>><b>`                                       | Order regions instead of guessing numbers: `shop>spawn` means shop wins     |
| `/wg priority`                                               | Same thing as a dialog: pick a region, above or below, and what to beat     |
| `/wg parent <id> [parent]`                                   | Inherit flags from another region. Name no parent to stop inheriting        |
| `/wg owner <add\|remove> <id> <player>`                      | Manage owners                                                               |
| `/wg member <add\|remove> <id> <player>`                     | Manage members                                                              |
| `/wg menu [id]`                                              | Open the region browser, or one region's flag editor                        |
| `/wg settings`                                               | Edit messages and cooldowns in-game                                         |
| `/wg bypass`                                                 | Toggle your own bypass                                                      |
| `/wg debug`                                                  | Toggle explanations: which flag refused you, and which region set it        |
| `/wg reload`                                                 | Reload config and messages, and retry worlds whose regions didn't load      |
| `/wg blacklist list [scope]`                                 | Show blacklist entries, `global` or one world's                             |
| `/wg blacklist add <scope> <items>`                          | Add an entry for some items, comma-separated                                |
| `/wg blacklist set <scope> <number> <option> [value]`        | Set or clear one option of an entry (`on-place`, `message`, …)              |
| `/wg blacklist remove <scope> <number>`                      | Remove an entry                                                             |
| `/wg blacklist whitelist <scope> <true\|false>`              | Turn whitelist mode on or off                                               |
| `/wg share <id>`                                             | Share a region with your other servers (see [Sharing regions](#sharing-regions-between-servers)) |
| `/wg unshare <id>`                                           | Stop sharing it. Every server keeps it as its own                           |
| `/wg shared`                                                 | List the shared regions, and whether their database answers                 |
| `/wg shared take <id>`                                       | Replace this server's own region with the shared one of the same name       |

Older spellings still work and always will. They are only left out of the help to keep the list short:
`define-cylinder`, `define-sphere`, `define-polygon` and their `redefine-` twins,
`addowner`, `removeowner`, `addmember`, `removemember`, `setparent`, `removeparent` and `unsetparent`. The short forms
`/wg i` (for `info`) and `/wg tp` (for `teleport`) work too. If you have any of these in a command block or a wiki page,
nothing needs changing.

Flags such as `-w <world>` go after the other arguments: `/wg flag spawn pvp deny -w world_nether`.

### Permissions

| Node                           | Grants                                            |
|--------------------------------|---------------------------------------------------|
| `uworldguard.region.define`    | `define`, in every shape                          |
| `uworldguard.region.redefine`  | `redefine`, in every shape                        |
| `uworldguard.region.remove`    | `remove`                                          |
| `uworldguard.region.select`    | `select`                                          |
| `uworldguard.region.list`      | `list`                                            |
| `uworldguard.region.teleport`  | `teleport`                                        |
| `uworldguard.region.info`      | `info`, `flags`, `here`                           |
| `uworldguard.region.flag`      | `flag`                                            |
| `uworldguard.region.flag.console` | Setting `command-on-entry`, `command-on-exit` and the two `console-command-on-*` flags |
| `uworldguard.region.priority`  | `priority`                                        |
| `uworldguard.region.setparent` | `parent`                                          |
| `uworldguard.region.members`   | Owner and member commands                         |
| `uworldguard.region.share`     | `share`, `unshare`, `shared`                      |
| `uworldguard.menu`             | `menu`                                            |
| `uworldguard.settings`         | `settings`                                        |
| `uworldguard.reload`           | `reload`                                          |
| `uworldguard.notify`           | See `notify-enter` / `notify-leave` announcements |
| `uworldguard.blacklist`        | `blacklist` commands                              |
| `uworldguard.blacklist.notify` | See blacklist `notify` announcements              |
| `uworldguard.debug`            | `debug`                                           |
| `uworldguard.bypass`           | Ignore region protection. **Default: off**        |
| `uworldguard.bypass.auto`      | Turn bypass on when you join. **Default: off**    |

Every node except `uworldguard.bypass` and `uworldguard.bypass.auto` defaults to operators. Commands
you lack permission for don't appear in tab-completion.

`/wg debug` is for working out why something was refused. While it is on, each refusal tells you which flag did it and
why: the region that set it to deny (naming the parent when the value is inherited), or that the flag is unset and you
are not a member of the region that decides. Blocked damage to you is explained the same way, and so is a pvp hit you
threw that a region stopped. Each flag explains at most once a second, and debug turns itself off when you log out.

### Flags

Set with `/wg flag <region> <flag> <value>`, or through `/wg menu <region>` if you'd rather click.
Clear a flag by leaving the value off.

Value types you'll see:

| Type    | Accepts                                       | Example                                                  |
|---------|-----------------------------------------------|----------------------------------------------------------|
| State   | `allow` / `deny`                              | `/wg flag spawn pvp deny`                                |
| Boolean | `true` / `false`                              | `/wg flag spawn fly true`                                |
| Number  | a number                                      | `/wg flag spawn walk-speed 0.3`                          |
| Text    | any string (MiniMessage where it's a message) | `/wg flag spawn greeting "<green>Welcome!"`              |
| List    | comma-separated                               | `/wg flag spawn deny-item-drops DIAMOND,NETHERITE_INGOT` |

Material, entity and potion-effect lists refuse the whole value if one entry can't be read, so a typo is never stored
as a shorter list. Values already saved still load, and the log names any entry it had to drop. Decimal flags refuse
`NaN` and `Infinity`.

State flags also take a **group** with `-g`, limiting who the rule applies to:

```
/wg flag spawn pvp deny -g nonmembers
```

Groups: `all` · `members` · `owners` · `nonmembers` · `nonowners` · `none`.
WorldGuard's spellings work too, so `non-members` and `non_members` are both accepted.

`entry` and `exit` follow WorldGuard's default: a value with no group applies only to players who are not members of
that region. Being a member of some other region at the same spot does not exempt anyone. To include members, set
`-g all` explicitly.

<details>
<summary><b>Protection</b>: who can touch what (44 flags)</summary>

`build` · `block-break` · `block-place` · `break-placed-only` · `interact` · `use` · `chest-access` · `pvp` ·
`damage-animals` · `fall-damage` · `ride` · `sleep` · `tnt` · `lighter` · `end-crystal-place` ·
`end-crystal-interact` · `worldedit` · `pistons` · `nonplayer-protection-domains` · `passthrough` ·
`entity-item-frame-destroy` · `entity-painting-destroy` · `entity-armor-stand-destroy` · `item-frame-rotation` ·
`vehicle-place` · `vehicle-destroy` · `potion-splash` ·
`firework-damage` · `use-anvil` · `respawn-anchors` · `use-dripleaf` · `sign-edit` · `tnt-prime` ·
`armor-stand-manipulate` · `mannequin-manipulate` · `vault-use` · `bucket-entity` ·
`bucket-fill` · `bucket-empty` · `shear` · `leash` · `name-entity` · `flower-pot` · `lectern`

`chest-access` covers containers, jukeboxes, chiseled bookshelves, shelves and decorated pots. It also covers storage
entities such as chest minecarts, chest boats and donkeys with chests, opened with either hand. A chest placed outside
a claim cannot join a claimed chest into a double chest. A brush cannot be aimed from outside at suspicious sand or
gravel inside a claim.

`interact` also covers locking or unlocking a baby animal's age with a golden dandelion (26.1) and swapping the item a
sulfur cube holds (26.2). Sitting on a cushion (26.3) needs `ride` as well as `entry`.

`item-frame-rotation` stops non-members putting items in frames or turning them. `nonplayer-protection-domains` is a
list of names. Regions that share a name let pistons, hoppers, dispensers, copper golems, growth and mobs act across
the border between them.

Sticky pistons cannot pull blocks into a claim. A dispenser outside a claim cannot shear or bottle a beehive inside it.

`tnt` covers TNT minecarts as well as primed TNT, for block damage and for damage to players and entities. The
victim's spot decides. A stranger's wind charge cannot push animals or armour stands inside a claim unless
`wind-charge` allows it there. The flag judges wind charge bursts only, not the same player's TNT. Carts and boats get
no knockback event from Paper, so a burst can still move them. Harmful splash and lingering potions follow
`damage-animals` when they hit animals.

`sign-edit` matters because signs are editable after placement since 1.20. `vault-use` and
`mannequin-manipulate` cover the trial-chamber vault (1.21) and the mannequin (26.x).

`bucket-fill` and `bucket-empty` govern scooping and pouring on their own. Set either one and it decides; leave both
unset and buckets fall back to `block-break` / `block-place` and the material lists, so configs written before these
flags existed are unaffected.

`passthrough` is the odd one: it makes a region *not* apply protection, letting lower-priority
regions decide instead.

`break-placed-only` is for arenas. Set it to `allow` alongside `block-place allow` and `block-break allow`, and players
can break only blocks a player placed in the region. The map itself survives, by hand and by explosion.
`allow-block-break` still lets you name map blocks that stay breakable, like glass. Placed blocks are remembered in the
chunk, so this survives restarts, and a block an arena reset put back counts as map again.
</details>

<details>
<summary><b>Entry &amp; exit</b>: who gets in, and what happens when they do (16 flags)</summary>

`entry` · `exit` · `entry-min-level` · `entry-max-level` · `player-count-limit` · `teleport` ·
`teleport-on-entry` · `teleport-on-exit` · `command-on-entry` · `command-on-exit` ·
`console-command-on-entry` · `console-command-on-exit` · `respawn-location` · `join-location` ·
`exit-override` · `exit-via-teleport`

`exit-via-teleport` closes the obvious hole in `exit`: without it, any `/tp`, home or warp walks
straight out of a region you can't walk out of. `exit-override` is the escape hatch that lets
someone leave anyway, so a mis-set `exit` doesn't trap people.

`player-count-limit` caps how many players may be inside at once. Everyone standing in the region
counts towards the number, but members, owners and anyone with bypass are never turned away. So a
region full of its own members is closed to outsiders while its members still come and go. It is
checked when someone crosses in, on foot or riding. Nobody already inside is ever pushed out by it.

`teleport` is where `/wg teleport <id>` sends a player. Without it they land above the region's centre.

`command-on-*` runs as the player, and `console-command-on-*` runs as the server. Setting any of the four needs
`uworldguard.region.flag.console` on top of `uworldguard.region.flag`. `%player%` is the player's name, and with
PlaceholderAPI installed other `%placeholders%` work too. Spaces are stripped from each placeholder's value, so a value
cannot add arguments to the command.

`entry-min-level` / `entry-max-level` accept a number, or a PlaceholderAPI `%placeholder%` if you
have PlaceholderAPI installed, which lets you gate entry on a level from another plugin.
</details>

<details>
<summary><b>Mobs &amp; explosions</b> (22 flags)</summary>

`mob-spawning` · `deny-spawn` · `allow-entity-damage` · `mob-damage` · `creeper-explosion` · `other-explosion` ·
`enderman-grief` · `ghast-fireball` · `wither-damage` · `enderdragon-block-damage` ·
`ravager-grief` · `snowman-trails` · `breeze-charge-explosion` · `lightning` · `mob-drops` ·
`exp-drops` · `raid` · `entity-transform` · `breed` · `tame` · `door-break` · `copper-golem`

`raid` stops raids starting, usually the one flag a spawn town wants. `copper-golem` gates
building one (26.x). Player-built golems are outside `mob-spawning` by design.

`exp-drops` covers XP from mobs, ores and other blocks, furnaces, XP bottles, fishing and breeding.

`mob-spawning` is a blanket toggle over *natural* spawns, including the endermite from a pearl and the chick from a thrown egg. `deny-spawn` is a list of entity types
that may never appear, whatever put them there (spawn egg, spawner or another plugin):
`/wg flag spawn deny-spawn CREEPER,minecraft:phantom`.

`allow-entity-damage` is a list of entity types anyone may hit, even where they can't build and
`damage-animals` is denied: `/wg flag spawn allow-entity-damage BAT,COD`.

Harm stops at the claim border, as in WorldGuard. A blast, mob or bolt with no player behind it counts as a member of
the claim it started in. It can break blocks and hurt animals, stands, frames and carts there, but not in a neighbouring
claim. TNT counts from where it was primed, not where it landed. A blast someone lit only breaks blocks where that
player can build.
`block-break allow` opens a claim to every blast, and `tnt allow` opens it to TNT. The explosion flags are also checked
where the victim stands, so a crystal or creeper at the edge of one region cannot hurt players in a neighbour that
denies it.
</details>

<details>
<summary><b>Environment</b>: fire, fluids, growth, decay (28 flags)</summary>

`fire-spread` · `lava-fire` · `lava-flow` · `water-flow` · `lava-harden` · `snow-fall` · `snow-melt` · `ice-form` ·
`ice-melt` · `leaf-decay` · `crop-growth` · `vine-growth` · `crop-trample` · `egg-trample` · `frostwalker` ·
`frosted-ice-melt` · `grass-growth` · `mycelium-spread` · `mushroom-growth` · `sculk-growth` ·
`rock-growth` · `coral-fade` · `copper-fade` · `moisture-change` · `soil-dry` · `tree-growth` ·
`sponge-absorb` · `chunk-unload`

`tree-growth` is the one growth that reaches well past the block it started on. Without it, a
sapling planted just outside can push its canopy straight through the border.

`moisture-change` freezes farmland hydration in both directions. `soil-dry` stops only the drying
half, which is the one that turns farmland back to dirt and breaks the crop above it.

`lava-harden` stops lava turning into obsidian, cobblestone, stone or basalt. `egg-trample` stops turtle and sniffer
eggs being trampled, the way `crop-trample` protects farmland. `rock-growth` covers dripstone and sulfur spikes (26.2).
</details>

<details>
<summary><b>Movement</b> (6 flags)</summary>

`enderpearl` · `chorus-fruit-teleport` · `glide` · `nether-portals` · `chambered-enderpearl` ·
`portal-create`

`nether-portals` governs travelling through a portal. `portal-create` governs lighting a new one.
</details>

<details>
<summary><b>Messages &amp; sound</b> (15 flags)</summary>

`greeting` · `farewell` · `greeting-title` · `farewell-title` · `chat-prefix` · `chat-suffix` ·
`deny-message` · `entry-deny-message` · `exit-deny-message` · `play-sounds` · `notify-enter` ·
`notify-leave` · `send-chat` · `receive-chat` · `teleport-message`

`notify-enter` / `notify-leave` announce crossings to staff holding `uworldguard.notify`. The flag
decides which regions announce. The wording lives in `messages.yml` under the same two names, where
`<player>` and `<region>` are filled in. Reword it, recolour it, or set it to `false` to silence
the announcements without unsetting the flags.

`send-chat` stops people talking inside a region. `receive-chat` stops them hearing it.

`deny-message` replaces the configured refusal text inside the region. It covers build and interact denials, and also
commands, item use, vehicles, end crystals, workbenches and entity interactions. `%what%` in it expands to what was
refused. `teleport-message` replaces the "Teleported to" line after `/wg teleport`. Set it empty to say nothing.
`greeting-title` / `farewell-title` split on a literal `\n` into title and subtitle.

All message flags are [MiniMessage](https://docs.advntr.dev/minimessage/): `<red>`, `<bold>`, gradients, the lot.
`chat-prefix` / `chat-suffix` wrap what a player says while they're inside.
</details>

<details>
<summary><b>Player state</b>: applied continuously while inside (24 flags)</summary>

`invincible` · `godmode` · `heal-amount` · `heal-min-health` · `heal-max-health` · `game-mode` ·
`give-effects` · `blocked-effects` · `hide-players` · `walk-speed` · `fly-speed` · `fly` ·
`keep-inventory` · `keep-exp` · `disable-collision` · `natural-health-regen` ·
`natural-hunger-drain` · `heal-delay` · `feed-delay` · `feed-amount` · `min-food` · `max-food` ·
`time-lock` · `weather-lock`

`time-lock` takes `day`/`night`/`noon`/`midnight` or a raw tick count. A value starting with `+` or `-`, such as
`+6000`, is an offset that keeps following the world clock. `weather-lock` takes `clear` or `downfall`. It also takes
`thunder_storm`, which shows as rain, since player weather has only clear and downfall. Both are client-side, so one
player in an eternal-night arena doesn't change the sky for everyone else.

`give-effects` normally last 15 seconds and refresh while the player stays inside. With `regions.infinite-effects:
true` in `config.yml` they are infinite instead. An effect lost to death, milk, a totem or `/effect clear` comes back
within 10 seconds. The effects go when the player leaves or logs out. On Paper they are also removed when the
plugin stops. On Folia and Canvas the plugin cannot reach players as it stops, so they are removed at the player's next
join with uWorldGuard installed. Remove the plugin and they stay.

`disable-collision` puts players in a no-collision team. Tab and nametag plugins, such as LuckPerms nametags, move
players into teams of their own, so uWorldGuard puts them back every 2 seconds while anyone is affected. The TAB plugin
is asked to do it itself, so prefixes and tab list order stay.
</details>

<details>
<summary><b>Items &amp; commands</b> (27 flags)</summary>

`disable-completely` · `disable-throw` · `wind-charge` · `villager-trade` · `permit-workbenches` ·
`inventory-craft` · `item-drop` · `item-pickup` · `deny-item-drops` · `deny-item-pickup` ·
`item-durability` · `allow-block-place` · `deny-block-place` · `allow-block-break` ·
`deny-block-break` · `allow-interact` · `deny-interact` · `blocked-cmds` · `allowed-cmds` · `crafter` · `hopper-transfer` ·
`dispense` · `enchant` · `brew` · `smelt` · `goat-horn` · `item-cooldowns`

`hopper-transfer` is judged at the destination, so it stops a hopper chain reaching under the
border to drain a region's chests. Hoppers judge both halves of a double chest. Copper golems follow the same rule,
judged from where they were built rather than where they stand, so a golem built outside a claim cannot take from or
fill a chest inside it even after walking in. A golem from before this rule counts as built where it was first seen
sorting. `crafter` covers the 1.21 auto-crafting block.

`item-drop` / `item-pickup` are blanket allow/deny. `deny-item-drops` / `deny-item-pickup` name
specific materials instead. The pickup flags cover arrows and tridents too.

`disable-throw true` stops players throwing eggs, snowballs, ender pearls, XP bottles and ice balls (26.4).

`goat-horn deny` stops players in the region sounding goat horns, in either hand. A horn blown outside the region can
still be heard inside, since vanilla plays it up to 256 blocks away.

`item-cooldowns` gives items a use cooldown, in seconds, with decimals allowed up to 3600:

```
/rg flag moshpit item-cooldowns iron_spear:3,diamond_spear:3
```

Players see the vanilla cooldown overlay. Right-click items start the cooldown after a use. For spears, a jab starts
it. During the cooldown only the Lunge push is held back, and the jab still hits. Holding back the push needs
PacketEvents.

The `allow-*` / `deny-*` block lists are the fine-grained override: `deny-block-break` blocks
those materials **even for members**, and `allow-block-break` permits them **even for outsiders**.
Handy for a survival spawn where anyone may harvest crops but nobody may break stone.

`allow-interact` does the same for right-clicks: anyone may use the listed blocks, whatever
`interact`, `use`, `chest-access`, `permit-workbenches` or the block's own flag says. Name the block as placed, so a
wall sign is `OAK_WALL_SIGN` and a potted flower is `POTTED_POPPY`.

```
/wg flag spawn allow-interact FURNACE,SMITHING_TABLE,CRAFTING_TABLE
```

`deny-interact` is the opposite: nobody may right-click the listed blocks, members and owners
included, whatever any other flag allows. It also stops items that would change the listed block, such as spawn eggs,
ender eyes, shovels and flint and steel. Blocks can still be placed against them while sneaking, so a hopper chain can
still be built. Players with bypass on are exempt.

```
/wg flag __global__ deny-interact HOPPER
```

`blocked-cmds` refuses the commands it lists. `allowed-cmds`, if you set it, refuses every command not on
its list. An entry with several words matches whole words, so `warp pvp` matches `/warp pvp` and
`/warp pvp now` but not `/warp pvpx`. Case and namespaced forms such as `/essentials:warp` are ignored.
</details>

### Configuration

`config.yml` ships with comments explaining every option. `/wg reload` applies all of it, `safezone-isolation` and
`stop-ghost-climb` included, except `storage`, `selection.wand-item`, `updates.check` and `compatibility`, which need a
restart.

A value counts as what it says, in quotes or not: `"false"`, `off` and `no` mean false, `"20"` means 20, and a single
name may stand where a list belongs. Up to 1.2.3 such a value was ignored and the default applied. The console names
those that count now at every start, until you write them without the quotes or as a list. A value nobody can make sense
of is named in the console, and in chat to staff with `uworldguard.reload`, together with what is used instead. Where
the choice affects protection, that is the stricter one. The same goes for region files, where a height or size that
can't be read locks the world like any other damage. `storage.sql.enabled` still has to be `true` or `false` without
quotes.

The main settings:

**Storage.** YAML by default, one file per world, with no setup. Switch to SQL if you'd rather:

```yaml
storage:
    type: sql
    auto-save-minutes: 5
    sql:
        enabled: true
        url: "jdbc:sqlite:plugins/uWorldGuard/regions.db"
```

A world gets its file or row with the first region or setting, so worlds nobody has edited leave nothing behind.

Give each server its own database: two servers sharing one overwrite each other's regions, which is not supported. To
have some regions on several servers, see [Sharing regions](#sharing-regions-between-servers).

If the database can't be opened at startup, every world is locked until it can, as described below. The console says what
is wrong, and nothing falls back to YAML files. Once the database runs, the worlds unlock without a restart. A change to
`storage.sql` itself still needs one.

The same happens when `config.yml` has a typo and may say that the regions are in a database: every world is locked, and
the console names the line. Repair it and run `/wg reload`. If the file clearly selects YAML, the server runs on with
every setting at its default until then. A typo that turns up at `/wg reload` changes nothing, the settings in force stay.

A wrong word also locks every world when the other setting selects SQL: `type: sqll` with `sql.enabled: true`, or
`type: sql` with `enabled: ture`. Correct it and run `/wg reload`. `type: yaml` or no `type` always means YAML, and so does
`type: sql` with `enabled: false` or without `enabled`, with a warning in the console.

**Moving regions between YAML and SQL.** Changing `storage.type` moves nothing. A world without regions in the new
storage is open like a new one, and the console warns if its regions are still in the other one. From SQL to YAML it can
only see that for an SQLite file. To move a world by hand, stop the server first. Its region file and its row in the table
`uwg_regions` hold the same text:

- YAML to SQL: put the whole text of `regions/<world>.yml` into the column `data` of the row whose `world` is the world's
  name. Make the row if there is none.
- SQL to YAML: save the text from `data` as `regions/<world>.yml`.

A MySQL or MariaDB server that stops answering makes a load or save fail after `storage.sql.read-timeout-seconds` (120),
or twice that with the MySQL driver on an encrypted connection. Autosaves try again at the next one. A world that was unloaded meanwhile stays in memory and is tried again, less and
less often, until it is stored. If it is loaded again first, it stays locked until then. When the server stops, the
final saves get `storage.shutdown-save-limit-seconds` (180) in total. A world that could not be saved by then is named
in the console and keeps what its last save stored.

For a remote MySQL or MariaDB on a slow link, add `?useCompression=true` to `storage.sql.url`. It sends about an eighth
of the data: with 30,000 regions at 20 Mbit/s and 50 ms, a save took 1.4 instead of 4.7 seconds and a load 1.1 instead of 4.2.

MySQL 8 keeps a log of every change for replication and restores (the binary log). Each save of a changed world adds
about twice the size of that world to it, 18 MB for 30,000 regions. A default MariaDB has this log switched off.

Each world is one row, and a default MariaDB takes at most 16 MB in one statement, which is roughly 50,000 regions. A
larger world is sent as a file upload (`LOAD DATA LOCAL`) and stored as the same row. That needs `local_infile` on the
server, which MariaDB has on and MySQL 8 has off, a `max_allowed_packet` of at least 16 MB, since a row stored under a
lower limit can't be read back, and the `INSERT` and `DELETE` permissions. Where it is not possible, the
console says which world is too large and what to set `max_allowed_packet` to. Raise it anyway if you back the database
up: a dump holding such a row can't be restored under the lower limit.

The database login needs `SELECT`, `INSERT`, `UPDATE`, `DELETE`, `CREATE` and `ALTER`. When a save lacks one, the
console names it, the stored regions stay as they are, and the changes stay in memory and are saved once it is granted.

**When a world's regions can't be loaded**, because its file is damaged or the database is down, that world is locked
rather than left open. Nobody can build, break, open containers, use blocks or fight there, and explosions, fire, fluids,
pistons, hoppers and mobs change nothing. Players can still move, teleport, leave and talk, and staff with `/wg bypass`
on can work. A world is locked in the same way for the moment its regions take to load.

WorldEdit is refused there too, `/delchunks` included. That one only writes a list, and WorldEdit deletes the chunks on
it at the next start, before anything can tell which worlds are locked. When the server stops, uWorldGuard therefore takes
the chunks of a world that is still locked, or was when it was unloaded, off that list. Only what staff with bypass on
have listed since it was locked stays. After a crash the list stays as it was, so look at `delete_chunks.json` in
WorldEdit's folder before you start the server again.

The console names the world, the reason and what to repair. Players who are refused see `world-locked` from
`messages.yml`. Nothing is saved for a locked world and its regions can't be edited, so what is stored stays as it is.
Staff with `uworldguard.reload` get the reason and the remedy in chat, when a world locks, when they join while one is
locked, and when it is open again.

uWorldGuard tries again after 10 seconds and then less and less often, up to every 5 minutes. A repaired file that has
its first and last line opens its world within about 10 seconds. One without them, from an older version, waits for its
turn and until nobody has written to it for a minute, since a half uploaded one can't be told from a complete one. Once
your upload is through, `/wg reload` tries at once. No restart is needed. If you delete a damaged file, its world stays
locked until you put another one there or run `/wg reload`, which then opens it without regions. A world that never had
stored regions is a new one, and is open as usual.

If uWorldGuard itself fails while starting, every world is locked in the same way until the server is restarted, and the
console shows the error. `/wg reload` can't undo that. Staff with `uworldguard.reload` are told when they join, and
`/wg bypass` works as always, so staff with `uworldguard.bypass` can go on working until the restart.

Parts nobody needs to be protected only cost themselves when they fail: menus, statistics, the update check, the log
files of the blacklist. So does the `disable-collision` flag, and the console then says that this flag doesn't work until
a restart. A mistake in `messages.yml` locks nothing either. The built-in messages are shown until you have repaired the
file and run `/wg reload`.

A region file ends with `# end of regions`. If its first line is there and that last line isn't, the file was cut off
and the world is locked, so keep both when you edit it by hand. Add regions between them. Whatever stands outside of them
is read as part of the file too, and a mistake there locks the world like one in between. So does anything that is there
twice, since only one of the two could be loaded: a second `regions:` line, two regions with the same name, or a second
`flags:` in one region. The console names it and the lines it is in, counted as your editor does. With both lines there,
a file may be left without any regions. In a file without them, write `regions: {}` for that. If you deleted the last
line yourself and no region is missing, add it again. Save the file as UTF-8.

The `regions` folder or a single region file can be a link to another drive. While that drive is missing, the worlds
stay locked and the link is left alone.

On UniverseSpigot, uWorldGuard detects the server and keeps regions in its built-in region service.
That service's files store them and its index answers lookups. Each world migrates automatically from the storage
configured above the first time it loads there, and `universe-migrated.txt` lists the worlds that have moved. The
configured storage keeps a full copy afterwards, since every save writes both, so moving back to Paper loses nothing. If
the server's region service isn't available, uWorldGuard uses the configured storage as normal.

**Movement detection.** This is the setting to reach for if your server is struggling.
`PlayerMoveEvent` fires many times per second per player, and it's the most expensive thing any
region plugin does.

```yaml
movement:
    mode: EVENT          # or TASK
    task-interval-ticks: 4
```

| Mode              | Cost scales with          | Trade-off                                                                                                                         |
|-------------------|---------------------------|-----------------------------------------------------------------------------------------------------------------------------------|
| `EVENT` (default) | how much players move     | Exact: a denied entry is cancelled before the player moves                                                                        |
| `TASK`            | player count and interval | Cheaper and predictable, but a denied crossing rubber-bands the player back afterwards, and effects can lag by up to one interval |

`TASK` also sweeps roughly once a second for anyone standing inside a region that refuses them.
That catches logging in inside a no-entry region, or a region being created around someone.
Neither is a crossing, so neither mode would otherwise notice.

**Turning owners and members off.** If your server decides everything with flags and never uses the trust lists, stop
consulting them:

```yaml
regions:
    membership-grants-trust: false
```

Read that literally before setting it. Owners and members stop being trusted *anywhere*, so a region with no `build`
flag denies every player including its own owner, and the only ways left to build there are a flag that allows it or
`/wg bypass`. The lists are still stored and still editable, so setting it back to `true` restores exactly what was
there. The plugin warns at every startup while it is off.

**Per-world event skipping.** If another plugin owns interactions in a creative or minigame world,
tell uWorldGuard to stay out of the way there:

```yaml
worlds:
    creative:
        events:
            whitelist-mode: false     # false = skip the listed events
            disabled:
                - BlockBreakEvent
                - BlockPlaceEvent
```

Events are named by their Bukkit class. Apply changes with `/wg reload`.

`EntityMoveEvent` stands for riders on animals, all but the player who steers, who counts as `PlayerMoveEvent`.
uWorldGuard no longer listens to that event itself, but the name keeps working here.

**Interaction whitelist.** `interact` and `use` are all-or-nothing: deny them and every right-click in the region goes
with them. List the blocks that should stay usable anyway:

```yaml
interaction:
    whitelist:
        - NOTE_BLOCK
        - ANVIL
        - ENCHANTING_TABLE
```

Anything left off the list keeps behaving as it did. Deny `interact` with the list above and trapdoors are protected
while note blocks, anvils and enchanting tables still work. Only the blanket check is skipped: flags naming a specific
block (`chest-access`, `use-anvil`, `permit-workbenches`,
`lectern`, `sign-edit`) still apply, so whitelisting a note block doesn't open every chest.

A single world can allow more than the global list does:

```yaml
worlds:
    creative:
        interaction:
            whitelist:
                - LEVER
```

The two add up: a block is exempt if either list names it. There's no way to take a globally whitelisted block back for
one world, so if only some worlds should allow it, put it in their lists rather than the global one. Apply changes with
`/wg reload`.

**Blacklist.** Restrict items and blocks everywhere, inside regions or not, the way WorldGuard's blacklist does. Each
entry names some items and says what happens for each thing a player might do with them:

```yaml
blacklist:
    use-as-whitelist: false
    logging:
        console: true
        file: true          # plugins/uWorldGuard/logs/blacklist-<date>.log
    entries:
        -   items: [ lava_bucket, water_bucket ]
            ignore-perms: [ spawn.builder ]
            ignore-groups: [ admin ]
            on-use: [ deny, tell, log ]
            message: "<red>No buckets here."
        -   items: [ tnt ]
            on-place: [ deny, notify, kick ]
            comment: "TNT"
```

| Rule              | When                                                   |
|-------------------|--------------------------------------------------------|
| `on-break`        | Breaking the block                                     |
| `on-place`        | Placing the block, or pouring the fluid from a bucket  |
| `on-interact`     | Right-clicking or stepping on the block                |
| `on-use`          | Right-clicking with the item, or eating or drinking it |
| `on-drop`         | Dropping the item                                      |
| `on-acquire`      | Picking it up or taking it from an inventory           |
| `on-equip`        | Putting it on as armour                                |
| `on-destroy-with` | Breaking any block while holding it                    |
| `on-dispense`     | A dispenser firing it                                  |

Actions are `deny`, `allow`, `tell` (tell the player), `notify` (staff with `uworldguard.blacklist.notify`), `log`,
`kick` and `ban`. `ignore-groups` is checked as the `group.<name>` permission, which LuckPerms grants to members. A
player is told, notified about and logged at most once per rule every three seconds, but refused every time. Picking
items up is refused silently, and as in WorldGuard, an `on-acquire` item clicked or scrolled to in the player's own
inventory is taken away.

Entries under `blacklist` apply in every world. A world's own entries go under `worlds.<name>.blacklist.entries` and add
to them, and `worlds.<name>.blacklist.use-as-whitelist` overrides the mode for that world. Whitelist mode works as
WorldGuard's does: a listed item is refused for every rule that doesn't say `allow`, and unlisted items are left alone.

Edit it in game with `/wg blacklist`, which applies changes at once and saves `config.yml`, or edit the file and run
`/wg reload`.

### Sharing regions between servers

Servers with the same map can share single regions, such as spawn on survival 1 to 4. It is off by default. Everything
else stays on its own server.

1. Make a MySQL or MariaDB database, and fill in `shared-regions` in `config.yml` on every server: the same `url`, a
   login, and the same `group`. Set `enabled: true` and restart. The login needs `SELECT`, `INSERT`, `UPDATE`, `DELETE`
   and `CREATE`.
2. Run `/wg share spawn` on one server. The others have it within about 2 seconds.

- **Same place, same world name.** A region lands in the world of the same name at the same coordinates. A server
  without that world leaves it out.
- **Everybody edits.** Flags, members, priority, shape and parent can be changed on any server, with the usual
  permissions. When two servers change the same region at the same moment, the last change counts.
- **`/wg remove` removes it everywhere.** `/wg unshare` leaves a copy on every server.
- **Parents.** The parent of a shared region has to be shared too, and first.
- **A server that has a region with that name already** keeps its own. The console and `/wg shared` say so, and
  `/wg shared take <id>` replaces it with the shared one.
- **Database down.** Shared regions still protect, also after a restart, but nobody can edit them until it is back. If
  another plugin edits one meanwhile and another server does too, the other server's version counts.
- A flag of a plugin only some servers have is kept by the others, but only works where that plugin is.
- Turning `enabled` off on one server leaves it with its own copies. When it is turned on again, copies that still say the
  same are shared again, and the others count as regions of its own until you run `/wg shared take <id>`.
- The address starts with `jdbc:mysql:` for MariaDB too.

The regions are also in each server's normal storage. Which of them are shared is in `shared-regions.yml`.

### Messages

`messages.yml` controls what players are told. Every entry is MiniMessage, and every entry can be
turned off by setting it to `false` or `""`.

```yaml
cooldown-seconds: 3

messages:
    no-permission: "<red>You don't have permission to do that here."
    world-locked: "<red>This world is locked while its regions are missing."
    entry-denied: "<red>You cannot enter this area."
    exit-denied: "<red>You cannot leave this area."
```

`no-permission` is the shared "you can't do that" message. To word it differently for one specific
flag, add `no-permission-<flag>`:

```yaml
messages:
    no-permission: "<red>You don't have permission to do that here."
    no-permission-chest-access: "<red>This container is locked."
    no-permission-block-break: false          # silence just this one
```

The two levels disable independently. A per-flag `false` silences only that flag, while disabling
`no-permission` silences everything that has no override of its own. `cooldown-seconds` stops the
same message repeating at a player who's spam-clicking.

Flags that can send a denial: `block-break`, `block-place`, `break-placed-only`, `interact`, `chest-access`,
`end-crystal-place`, `end-crystal-interact`, `villager-trade`, `permit-workbenches`,
`inventory-craft`, `disable-completely`, `disable-throw`, `deny-item-drops`, `blocked-cmds`, `goat-horn`,
`item-frame-rotation`.

> Editing a message through `/wg settings` rewrites `messages.yml` and **drops the comments** in it.
> Your values are kept, but the explanatory comments are lost.

### Optional integrations

All optional. Install them or don't, nothing breaks either way.

| Plugin             | What it adds                                                                                                                           |
|--------------------|----------------------------------------------------------------------------------------------------------------------------------------|
| **WorldEdit**      | Use WorldEdit selections instead of the built-in wand. Required for polygon regions. Activates the WorldGuard API compatibility layer   |
| **PlaceholderAPI** | `%placeholders%` in message flags, command flags and `entry-min-level` / `entry-max-level`                                             |
| **TAB**            | `disable-collision` keeps TAB's prefixes and tab list order. Needs TAB 5.4.0 or newer on this server, not only on the proxy             |

### What PacketEvents is used for

PacketEvents is required, not optional. The menus run on it, and it holds back the spear Lunge push during an
`item-cooldowns` cooldown. It also carries `disable-collision` where the server alone can't.

On Paper that is only a niche case. uWorldGuard's no-collision team lives on the *main*
scoreboard, which is what the server itself reads, so collision is disabled server-side for everyone. But collision is
also predicted on every client, and a player another plugin has moved to a per-player scoreboard never receives that
team. PacketEvents sends the team to those clients directly.

It goes to every such client, not just the affected player: each client predicts collision for *its own* player, so a
bystander who does not know you are uncollidable keeps pushing themselves off you and rubber-bands against a server that
disagrees.

Everyone who crosses in the same tick is sent as one change per client, so a crowd entering an arena together costs each
client one packet. A player who has a team on the viewer's own scoreboard gets a team of their own that carries its
nametag, and goes back to it on leaving.

Tab and nametag plugins (LuckPerms nametags) move players into their own teams on the main scoreboard, and a
player can be in only one team per scoreboard. While anyone is collision-disabled, uWorldGuard checks every 2 seconds
and puts those players back, re-sending the packet team with them.

**With the TAB plugin**, uWorldGuard sends no team for a player whose nametag TAB draws. It asks TAB to turn collision off
in the team TAB already gave them, and hands the decision back when they leave, so a collision rule set in TAB's config
applies again. Where TAB draws no nametag (its `scoreboard-teams` are off, or its `disable-condition` applies to the
player) uWorldGuard's own team is used, and a change between the two is picked up within 2 seconds. On Paper the server
also keeps these players in a team named `uwg_nopush`, which no client is told about, so they do not push animals,
minecarts and boats either. A player who is already in another plugin's team on the main scoreboard is left there.

**On Folia and Canvas**, the server refuses teams on the main scoreboard, so there is no server-side team at all. The
server still lets players inside push animals, minecarts and boats there, with or without TAB.
`disable-collision` then works only through PacketEvents: every client is sent the team, and players who join while
someone is collision-free get it within 2 seconds. Another tab plugin that blocks other plugins' team packets stops it,
so use that plugin's own collision setting instead.

A client disconnects when it is told to remove a player from a team they are not in. uWorldGuard's packet teams take
players out of the team another plugin put them in, so from the first one it sends, it checks outgoing team packets and
corrects any removal that would do this.

A player who joins on, or is moved to, a per-player scoreboard while others are inside a `disable-collision` region is
sent the team within 2 seconds. When uWorldGuard is disabled, every client is sent the packet teams' removal, on Folia
too. A plugin that sends its teams as packets only has to send a player's nametag again after they leave the region.

### WorldGuard compatibility

uWorldGuard can stand in for WorldGuard: plugins built against the WorldGuard 7 API (mcMMO, shop plugins, quest
plugins, …) link against a bundled compatibility layer that answers with uWorldGuard's regions and flags.

- **Requirements:** WorldEdit (or FAWE) must be installed, because the WorldGuard API is built on WorldEdit types.
  Without it the layer stays off and uWorldGuard runs normally.
- **Remove `WorldGuard.jar`.** uWorldGuard *provides* the plugin name "WorldGuard"; the real plugin and the
  compatibility layer cannot coexist. uWorldGuard detects the conflict and keeps the layer off with a loud log message.
- Plugins that `depend`/`softdepend` on WorldGuard load and order correctly;
  `getPlugin("WorldGuard")` resolves to uWorldGuard.
- **Version checks:** a plugin that gates its WorldGuard hook on a version string starting with `7` would decline to
  hook against a 1.x plugin, even though the API is present, and Paper attaches no version to a *provided* plugin name.
  So uWorldGuard publishes the WorldGuard API level it implements (`7.0.18`) in place of its own version, through the
  legacy `getDescription()` those plugins read. The Paper plugin metadata keeps the real version, so spark shows it.
  uWorldGuard's own log lines, its update check and bStats use the real version too. PvPManager and BetonQuest are two
  that need this; set
  `compatibility.report-version` to `none` in `config.yml` to publish the real version instead, or to a version of your
  own. A few plugins read the version out of `plugin.yml` in the jar rather than from the plugin metadata, which a
  `paper-plugin.yml` plugin does not ship; uWorldGuard answers that read with a WorldGuard descriptor carrying the same
  published version. MythicMobs is one, and without it logs only `Failed to enable support for WorldGuard`.
- **Flags another plugin registers under a name uWorldGuard already uses** are accepted rather than rejected.
  uWorldGuard implements every WorldGuardExtraFlags flag natively, so on a strict registry that plugin cannot register a
  single one of its 25 flags and takes itself down at boot. The registration is a no-op instead: uWorldGuard keeps
  handling the flag, and the registrant's own handlers read nothing and do nothing. Two *plugins* claiming one new name
  still conflict, as on WorldGuard.
- **`DisallowedPVPEvent`** is fired when the `pvp` flag is about to deny an attack, and cancelling it lets the attack
  through, so a combat plugin can put its own rules above the flag. PvPManager registers a listener for it and refuses
  its whole WorldGuard hook when the class is absent. uWorldGuard also fires it for fire-aspect and flame-bow ignition,
  which it blocks in a `pvp: deny` region and WorldGuard does not, so an override reaches that too rather than applying
  to half the attack.
- **Session handlers** registered through `SessionManager.registerHandler` are driven by uWorldGuard's own movement
  tracker. `testMoveTo` and `onCrossBoundary` fire on every region crossing, with walking, swimming, gliding, riding,
  mounting, teleporting and respawning each reporting their own `MoveType`. `tick` runs once a second, and
  `initialize`/`uninitialize` on join and quit. A change of world always counts as a crossing, even between two worlds with no
  regions. `Session.getHandler` also finds WorldGuard's built-in handlers (`GodMode`, `WaterBreathing`,
  `InvincibilityFlag` and the rest). uWorldGuard applies those flags itself, so the built-ins only hold what a plugin
  sets on them. One deviation: the tick is once a second rather than every server tick.
- **Behaving like WorldGuard:** `RegionManager.removeRegion(id)` removes the region's children too.
  `queryAllValues` stops below the highest priority that set a value. `hasBypass` is false for a player whose session
  has bypass turned off. Setting `block-trampling` sets both `crop-trample` and `egg-trample`. A plugin that asks for
  the `build` flag in a claim hears about that claim, not about the `build` value of a region under it.
- **Importing** with `/wg migrate worldguard` (`uworldguard.admin.migrate`) warns when a world's `__global__` has
  members or owners, since building outside every region is then limited to them. An imported `spawn` flag with no
  group gets the `members` group, as WorldGuard implies.
- **Staff and other plugins:** ChestShop, LWC, BreweryX and others let staff past their region check. They go by
  `/uwg bypass`, so it has to be on. The permission alone does nothing, and neither does
  `worldguard.region.bypass.<world>`. When a plugin asks whether a player may claim, redefine or otherwise change a
  region, WorldGuard's documented permissions count (`worldguard.region.claim`,
  `worldguard.region.redefine.own.<region>` and so on), and so does uWorldGuard's own one for the same command.
- **Not there:** WorldGuard's own commands, listeners, blacklist and storage classes. WGExtender and
  WorldGuard-Translator change WorldGuard through those, so they do not work with uWorldGuard. BlokClaims needs one
  only for undoing its import from other claim plugins.
- **Group flags** (`group.<name>` domains) resolve from the `group.<name>` permission node, which is what Vault-backed
  permissions plugins publish. Offline players never match.
- `/uwg compat` shows whether the layer is active, what API surface plugins have used, and which calls hit unimplemented
  stubs. Check it first when a plugin misbehaves.
- This is **not** EngineHub's WorldGuard. Report issues with it to uWorldGuard, not to EngineHub.

---

## For developers

### Getting the API

The API module is published to your local Maven repo:

```bash
./gradlew :api:publishToMavenLocal
```

```kotlin
repositories { mavenLocal() }

dependencies {
    compileOnly("com.tricrotism:uworldguard-api:1.2.4")
}
```

`compileOnly` is correct. The API classes ship **inside** the uWorldGuard jar and are loaded from
its classloader at runtime, so don't shade them.

Declare the dependency so load order is guaranteed:

```yaml
# paper-plugin.yml
dependencies:
    server:
        uWorldGuard:
            load: BEFORE
            required: true
            join-classpath: true
```

### Querying regions

```java
RegionQuery query = UWorldGuardApi.createQuery();

// Can this player build here?
boolean canBuild = query.testBuild(location, player);

// Is a state flag allowed here? (respects group qualifiers when you pass the player)
boolean pvp = query.testState(location, Flags.PVP, player);

// Read a typed flag value, null when unset
String greeting = query.queryValue(location, Flags.GREETING);
```

`UWorldGuardApi.isAvailable()` tells you whether the plugin is enabled. `regionContainer()` and
`createQuery()` throw `IllegalStateException` if it isn't. The container is also registered with
Bukkit's services manager if you prefer that lookup:

```java
RegionContainer container = getServer().getServicesManager().load(RegionContainer.class);
```

For repeated checks at one spot, resolve the set once instead of calling `query` per flag:

```java
ApplicableRegionSet set = query.getApplicableRegions(block);
if (!set.testState(Flags.BLOCK_BREAK, player.getUniqueId())) {
    // denied
}
```

`RegionQuery` overloads accept `Location`, `Block`, `Entity`, or raw `(World, x, y, z)`. Prefer the
raw form in hot paths to skip constructing a `Location`.

### Editing regions

Edit through a `RegionEditor`, not by calling setters on regions directly:

```java
RegionEditor editor = UWorldGuardApi.editor(world); // null while the world's regions are loading
if (editor == null) return;

ProtectedRegion claim = new ProtectedCuboidRegion("claim-" + player.getName(), min, max);
switch (editor.create(claim, player)) {
    case APPLIED -> editor.addPlayer(claim, RegionMembershipChangeEvent.Role.OWNER, player.getUniqueId(), player);
    case ALREADY_EXISTS -> player.sendMessage("You already have a claim.");
    case CANCELLED -> {} // another plugin refused, and has already told the player why
    default -> {}
}

editor.setFlag(claim, Flags.PVP, State.DENY, player);
editor.setFlag(claim, Flags.CHEST_ACCESS, State.DENY, RegionGroup.NON_MEMBERS, player); // value and group as one edit
```

The editor is what uWorldGuard's own commands and menus use, so an edit from your plugin behaves exactly like one an
operator made:

- It fires the matching edit event, so other plugins can veto your edits the same way they veto an operator's.
- It saves. A direct `region.setFlag(...)` is never written to disk unless you also call `markDirty()`, and until you
  do, checks that skip worlds where no region uses a flag can skip yours.
- It skips edits that change nothing, without firing anything.
- It returns an `EditResult` instead of throwing: `APPLIED`, `UNCHANGED`, `CANCELLED`, `NOT_FOUND`, `ALREADY_EXISTS` or
  `INVALID` (a bad id, a parent cycle, or a shape change aimed at the global region).

Pass the player the edit is for as the actor, and they are told when another plugin refuses it. Pass `null` for an edit
your plugin makes on its own behalf. Several priorities can be set as one edit with `setPriorities`, so a reorder is
applied completely or not at all.

### Finding overlapping regions

Before creating a claim, ask what it would touch:

```java
List<ProtectedRegion> overlapping = manager.getRegionsIntersecting(min, max);
```

Corners can come in either order, the global region is never included, and results are highest priority first. It
compares bounding boxes, so for cylinders, spheres and polygons a hit means *may* overlap. It looks only at regions
near the box, but it builds a list each time, so call it when a claim is made, not on movement.

### Respecting bypass

```java
if (UWorldGuardApi.hasBypass(player)) {
    return; // staff with /uwg bypass on: let them through, as uWorldGuard does
}
```

True when the player has bypass switched on *and* still holds `uworldguard.bypass`. If your plugin enforces protection
of its own, checking this keeps staff from being waved through by uWorldGuard and stopped by you.

### Knowing when regions are ready

A world loaded into a running server has its regions read in the background, and until that finishes, or while they
can't be read, `RegionContainer.get(world)` returns a locked manager. Every build, container and pvp check on it is
refused, edits throw `IllegalStateException`, and `isLocked()` tells you why. Don't take a region you can't find in a
locked manager for deleted. Build per-world caches on
`RegionsLoadedEvent` instead of `WorldLoadEvent`, and drop them on `RegionsUnloadedEvent`:

```java
@EventHandler
public void onRegionsLoaded(RegionsLoadedEvent event) {
    cache.put(event.getWorld().getUID(), buildIndex(event.getManager()));
}

@EventHandler
public void onRegionsUnloaded(RegionsUnloadedEvent event) {
    cache.remove(event.getWorld().getUID());
}
```

Worlds present at startup load while uWorldGuard enables, before your plugin does, so read those in your own
`onEnable`. For worlds loaded later, `RegionsLoadedEvent` is asynchronous.

### Region enter and exit events

Rather than diffing region sets on `PlayerMoveEvent` yourself, listen for the crossing:

```java
@EventHandler
public void onEnter(RegionEnterEvent event) {
    Player player = event.getPlayer();
    ProtectedRegion region = event.getRegion();
}
```

`RegionExitEvent` is the other direction, and both extend `RegionBoundaryEvent` if you want to catch them together. They
fire once per region actually crossed, so walking around inside a region produces nothing, and stepping into three
overlapping regions at once produces three events.

They are not cancellable. The crossing has already been allowed by the time they fire, because the
`entry` and `exit` flags decide that first. Turn a player back by teleporting them.

One threading note: these fire on the region thread that owns the destination, which under Folia is not a single shared
thread. The player and the region are safe to touch there; anything else needs a hop to its own owner.

### Region edit events

Every deliberate edit to a region fires a cancellable event before it is applied, so a plugin can veto one without
intercepting commands or reaching in with reflection:

| Event                         | Fired before                                   | Extra                                                    |
|-------------------------------|------------------------------------------------|----------------------------------------------------------|
| `RegionCreateEvent`           | a region is added                              | the region, not yet in the world                         |
| `RegionRedefineEvent`         | a region is reshaped                           | `getReplacement()`, the new shape                        |
| `RegionRemoveEvent`           | a region is removed                            | last chance to read it                                   |
| `RegionFlagChangeEvent`       | a flag is set, cleared, or narrowed to a group | `getFlag()`, old/new value, old/new group                |
| `RegionPriorityChangeEvent`   | a priority changes                             | `getOldPriority()`, `getNewPriority()`                   |
| `RegionParentChangeEvent`     | a parent is set, changed or cleared            | `getOldParent()`, `getNewParent()`                       |
| `RegionMembershipChangeEvent` | an owner or member is added or removed         | `getRole()`, `getPlayer()` or `getGroup()`, `isAdding()` |

```java
@EventHandler
public void onFlag(RegionFlagChangeEvent event) {
    if (event.getFlag() == Flags.PVP && !event.getActor().hasPermission("mine.pvp")) {
        event.setCancelMessage(Component.text("PvP is set by staff here."));
        event.setCancelled(true);
    }
}
```

All of them extend `RegionChangeEvent`, which carries the world, the region and the actor. They fire for edits made
through commands, through `/uwg menu`, and through any plugin using a `RegionEditor`, so a veto cannot be sidestepped by
clicking instead of typing. `getActor()` is null for an edit a plugin makes on its own behalf. Setting a cancel message
replaces the generic refusal shown to the actor.

A reorder (`/uwg priority shop>spawn`, the priority dialog, or `setPriorities`) fires one `RegionPriorityChangeEvent`
per region that moves, all before any is applied, and cancelling any one cancels the whole reorder.

These report edits, not history. Loading a world does not fire them, and neither does a WorldGuard import or a direct
`RegionManager` / `ProtectedRegion` setter, which is one more reason to edit through a `RegionEditor`.

Each event fires on the thread doing the edit and `isAsynchronous()` says which. Adding an owner or member by name is
usually async, because resolving the name reads player data off disk. Check before touching the Bukkit API from a
listener.

### Registering your own flags

Flags are a registry, so your plugin can add its own and they'll show up in commands, tab-completion
and the GUI like any built-in:

```java
public static final StateFlag MY_FLAG =
        Flags.register(FlagCategory.PROTECTION, new StateFlag("my-flag", true));
```

Register during your plugin's load or enable. Registering after regions have loaded is fine: stored values for a flag
nobody has registered yet are kept exactly as written and saved unchanged, and they take effect the moment the flag
registers. Registering a name that's already taken throws
`IllegalStateException`.

A flag belongs to the plugin that registered it. When that plugin disables, its flags are released:
their region values go back to being kept as written, and the name is free to register again. That is what makes
hot-swapping a plugin work, with a tool such as [Cork](https://github.com/xyzeva/cork)
or anything else that disables a plugin before loading its replacement. The reloaded copy registers the same names and
every region gets its values back. Plugins using the WorldGuard API get the same treatment, and their session handlers
are unregistered along with their flags, so a reload never leaves two copies of a handler running.

uWorldGuard itself can be swapped with Cork too (`/cork reload uWorldGuard`). A plugin built against uWorldGuard or the
WorldGuard API stays linked to the copy it loaded with, so uWorldGuard disables those plugins first, and the new copy
reloads them through Cork once it is up. That covers plugins that depend or soft-depend on WorldGuard or uWorldGuard,
plugins that registered flags or session handlers, and anything depending on those. Without Cork they stay disabled and
the log names them. The first swap from a release older than this one only reloads the plugins that declare a
dependency, so restart for that upgrade if a plugin uses the API without declaring it.

Flag types available: `StateFlag` (allow/deny + group), `BooleanFlag`, `IntegerFlag`, `DoubleFlag`,
`StringFlag`, `StringSetFlag`, `MaterialSetFlag`, `PotionEffectSetFlag`. Subclass `Flag<T>` for
anything else, implementing `parse`, `marshal` and `unmarshal`.

Each registered flag gets a dense `getIndex()`, stable for the JVM's lifetime, so you can key a bitset on it rather than
hashing. A flag re-registered after its plugin reloads gets its old index back.

### Region types

`ProtectedCuboidRegion`, `ProtectedCylinderRegion`, `ProtectedSphereRegion`,
`ProtectedPolygonRegion`, and `GlobalProtectedRegion` (a whole world, priority-wise below everything). Three more match
the shapes UniverseSpigot has:

- `ProtectedPolyhedronRegion`: the convex hull of a set of points, up to 1,000,000 blocks on each axis.
- `ProtectedCompositeRegion`: named parts under one id. A block is inside if any part holds it.
- `ProtectedCarvedRegion`: a solid with named holes cut out. A block in a hole is not in the region.

Parts and holes are ordinary regions used for their shape only, and can nest. All of these extend
`ProtectedRegion`. Get a world's `RegionManager` from
`RegionContainer.get(world)`, and check `isLocked()` on it, since that world's regions may not be loaded.

### Threading

**This plugin is Folia-compatible, which constrains how you call it.**

- Region queries are thread-safe and allocation-light. Call them from any thread.
- Anything you *do* with the answer (moving a player, changing a block, opening an inventory)
  belongs on the region thread that owns that location, via `RegionScheduler` or the entity's own
  `EntityScheduler`.
- There is no single main thread. `Bukkit.getScheduler()` and `BukkitRunnable` are broken under
  Folia, so don't reach for them.

### Building

```bash
./gradlew shadowJar
```

Output: `plugin/build/libs/uWorldGuard-<version>.jar`. Requires JDK 25. The InvUI fork comes from GitHub Packages,
which needs a token to read, so put `gpr.username` and `gpr.password` (a token with `read:packages`) in
`~/.gradle/gradle.properties` first. Gradle itself runs on JDK 25 too (`gradle/gradle-daemon-jvm.properties`), so it
compiles in its own process instead of starting extra ones.

```bash
./gradlew runServer     # test server on the target Minecraft version
```

The project is two modules: `api/` (public, no NMS, published as `uworldguard-api`) and `plugin/`
(implementation). The SQLite and MySQL drivers are **not** shaded, the server brings both. Don't add a `PluginLoader`
that downloads anything: when a download fails, the server starts without uWorldGuard and every region is open.
bStats and InvUI are shaded and relocated out of the way. Commands use a small built-in library
(`plugin/.../commands/framework`) that registers them through Paper's Brigadier API, so there is no
command framework to download.

> **One jar, every supported version.** The build compiles against the 1.21.11 API and runs on
> 1.21.11 and 26.x. InvUI is the PacketEvents fork (`invui` in `gradle/libs.versions.toml`), which
> reaches the client through PacketEvents rather than server internals, so unlike stock InvUI it does
> not tie a build to one Minecraft release.

---

## License

See [LICENSE.md](LICENSE.md).

**WorldGuard API compatibility layer:** uWorldGuard ships a WorldGuard API compatibility layer:
the `com.sk89q.worldguard.*` classes bundled in the jar are an independent, clean-room reimplementation of WorldGuard
7's public API, provided solely for interoperability with plugins built against that API. This module is licensed
**LGPL-3.0-or-later**; its source lives in
[`wg-compat/`](wg-compat/) of the uWorldGuard repository, and the license texts ship inside the jar at
`META-INF/licenses/wg-compat/`. The remainder of uWorldGuard keeps its existing license. WorldGuard is a project of the
EngineHub team; uWorldGuard is not affiliated with or endorsed by EngineHub or sk89q, and "WorldGuard" is used only to
describe compatibility. So that plugins written for WorldGuard 7 will hook into it, uWorldGuard tells other plugins it
is version 7.0.18 by default (see `compatibility.report-version` above). Its own version is 1.x.
