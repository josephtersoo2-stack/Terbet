<?php
declare(strict_types=1);

$pdo = Database::connection();
$user = Auth::requireAuthenticatedDevice($pdo);
$deviceUuid = (string)$user['device_uuid'];
$body = Response::readJsonBody();

$strategies = is_array($body['strategies'] ?? null) ? $body['strategies'] : [];
$targets = is_array($body['targets'] ?? null) ? $body['targets'] : [];
$ledger = is_array($body['ledger'] ?? null) ? array_slice($body['ledger'], 0, 100) : [];

$syncedStrategyIds = [];
$syncedTargetIds = [];
$syncedLedgerIds = [];

try {
    $pdo->beginTransaction();

    $stratStmt = $pdo->prepare(
        'INSERT INTO cloud_strategies (cloud_strategy_id, device_uuid, name, type, config_json, updated_at) ' .
        'VALUES (:id, :uuid, :name, :type, :cfg, :upd) ' .
        'ON DUPLICATE KEY UPDATE name = VALUES(name), type = VALUES(type), config_json = VALUES(config_json), updated_at = VALUES(updated_at)'
    );
    foreach ($strategies as $s) {
        if (!is_array($s) || empty($s['id'])) {
            continue;
        }
        $stratStmt->execute([
            ':id' => substr((string)$s['id'], 0, 64),
            ':uuid' => $deviceUuid,
            ':name' => substr((string)($s['name'] ?? ''), 0, 64),
            ':type' => substr((string)($s['type'] ?? 'MARTINGALE'), 0, 32),
            ':cfg' => (string)($s['config_json'] ?? '{}'),
            ':upd' => (int)($s['updated_at'] ?? time() * 1000),
        ]);
        $syncedStrategyIds[] = (string)$s['id'];
    }

    $targetStmt = $pdo->prepare(
        'INSERT INTO cloud_targets (cloud_target_id, device_uuid, timeframe, target_amount, current_amount, start_time, end_time, status, splits_json, updated_at) ' .
        'VALUES (:id, :uuid, :tf, :ta, :ca, :st, :et, :status, :splits, :upd) ' .
        'ON DUPLICATE KEY UPDATE timeframe = VALUES(timeframe), target_amount = VALUES(target_amount), current_amount = VALUES(current_amount), ' .
        'status = VALUES(status), splits_json = VALUES(splits_json), updated_at = VALUES(updated_at)'
    );
    foreach ($targets as $t) {
        if (!is_array($t) || empty($t['id'])) {
            continue;
        }
        $targetStmt->execute([
            ':id' => substr((string)$t['id'], 0, 64),
            ':uuid' => $deviceUuid,
            ':tf' => substr((string)($t['timeframe'] ?? 'DAILY'), 0, 16),
            ':ta' => (string)($t['target_amount'] ?? '0.00'),
            ':ca' => (string)($t['current_amount'] ?? '0.00'),
            ':st' => (int)($t['start_time'] ?? 0),
            ':et' => (int)($t['end_time'] ?? 0),
            ':status' => substr((string)($t['status'] ?? 'ACTIVE'), 0, 16),
            ':splits' => (string)($t['splits_json'] ?? '[]'),
            ':upd' => (int)($t['updated_at'] ?? time() * 1000),
        ]);
        $syncedTargetIds[] = (string)$t['id'];
    }

    // Immutable ledger rows: INSERT IGNORE guarantees strict idempotency on network retries
    $ledgerStmt = $pdo->prepare(
        'INSERT IGNORE INTO cloud_bet_ledger ' .
        '(ledger_id, device_uuid, provider_id, game_id, strategy_name, execution_mode, timestamp, stake, target_odds, crash_multiplier, result, pnl, balance_after, martingale_step) ' .
        'VALUES (:id, :uuid, :prov, :game, :sname, :mode, :ts, :stake, :todds, :crash, :res, :pnl, :bal, :step)'
    );
    foreach ($ledger as $row) {
        if (!is_array($row) || empty($row['id'])) {
            continue;
        }
        $ledgerStmt->execute([
            ':id' => substr((string)$row['id'], 0, 64),
            ':uuid' => $deviceUuid,
            ':prov' => substr((string)($row['provider_id'] ?? ''), 0, 32),
            ':game' => substr((string)($row['game_id'] ?? ''), 0, 32),
            ':sname' => substr((string)($row['strategy_name'] ?? ''), 0, 64),
            ':mode' => substr((string)($row['execution_mode'] ?? 'PAPER'), 0, 8),
            ':ts' => (int)($row['timestamp'] ?? 0),
            ':stake' => (string)($row['stake'] ?? '0.00'),
            ':todds' => (string)($row['target_odds'] ?? '1.50'),
            ':crash' => (string)($row['crash_multiplier'] ?? '1.00'),
            ':res' => substr((string)($row['result'] ?? 'LOSS'), 0, 16),
            ':pnl' => (string)($row['pnl'] ?? '0.00'),
            ':bal' => (string)($row['balance_after'] ?? '0.00'),
            ':step' => (int)($row['martingale_step'] ?? 1),
        ]);
        $syncedLedgerIds[] = (string)$row['id'];
    }

    $pdo->commit();
} catch (Throwable $e) {
    if ($pdo->inTransaction()) {
        $pdo->rollBack();
    }
    Response::error('Batch sync failed', 500);
}

Response::json([
    'ok' => true,
    'synced_strategy_ids' => $syncedStrategyIds,
    'synced_target_ids' => $syncedTargetIds,
    'synced_ledger_ids' => $syncedLedgerIds,
]);
