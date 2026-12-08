A super simple fork of ajLeaderboards that doesn't just keep making threads until your CPU explodes. Thats all.

## Player data transfer API

The optimized fork exposes a transactional API that moves every leaderboard row and cached extra from one UUID to another:

```java
LeaderboardPlugin ajLeaderboards = JavaPlugin.getPlugin(LeaderboardPlugin.class);

TransferRequest request = TransferRequest.builder(sourceUuid, targetUuid)
        .mergePolicy(MergePolicy.SUM_SCORES)
        .targetName(targetName)
        .targetDisplayName(targetDisplayName)
        .build();

ajLeaderboards.getTransferDataApi().transferDataAsync(request)
        .thenAccept(result -> {
            // Check result.getStatus(): TRANSFERRED, NO_SOURCE_DATA, or TARGET_CONFLICT
        });
```

Before a move, integrations can call `exportDataAsync(playerUuid)` to obtain an
immutable, versioned `TransferSnapshot` containing every board row and cached
extra for that UUID. The export uses the same transfer lock and a read-only
database transaction, so it can be serialized as a point-in-time backup without
changing leaderboard data or invalidating caches.

Available merge policies are:

- `REJECT_IF_TARGET_EXISTS`: roll back without changing anything if the target has any leaderboard or extra data.
- `SOURCE_WINS`: source values replace collisions at the target.
- `TARGET_WINS`: target values are kept on collisions; source-only data is still moved.
- `SUM_SCORES`: numeric leaderboard values are combined. Target string extras win on collisions.

`transferData(...)` is synchronous and performs blocking database I/O. Call it only from an asynchronous thread, or use `transferDataAsync(...)` from server code. All boards and extras commit in one JDBC transaction; SQL failures roll the operation back.
