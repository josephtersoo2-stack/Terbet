<?php
declare(strict_types=1);

$pdo = Database::connection();
$user = Auth::requireAuthenticatedDevice($pdo);
$deviceUuid = (string)$user['device_uuid'];
$since = max(0, (int)($_GET['since'] ?? 0));

$sStmt = $pdo->prepare(
    'SELECT cloud_strategy_id AS id, name, type, config_json, updated_at ' .
    'FROM cloud_strategies WHERE device_uuid = :uuid AND updated_at >= :since'
);
$sStmt->execute([':uuid' => $deviceUuid, ':since' => $since]);
$rawStrategies = $sStmt->fetchAll();
$strategies = array_map(static function (array $row): array {
    return [
        'id' => (string)$row['id'],
        'name' => (string)$row['name'],
        'type' => (string)$row['type'],
        'config_json' => (string)$row['config_json'],
        'updated_at' => (int)$row['updated_at'],
    ];
}, $rawStrategies);

$tStmt = $pdo->prepare(
    'SELECT cloud_target_id AS id, timeframe, target_amount, current_amount, start_time, end_time, status, splits_json, updated_at ' .
    'FROM cloud_targets WHERE device_uuid = :uuid AND updated_at >= :since'
);
$tStmt->execute([':uuid' => $deviceUuid, ':since' => $since]);
$rawTargets = $tStmt->fetchAll();
$targets = array_map(static function (array $row): array {
    return [
        'id' => (string)$row['id'],
        'timeframe' => (string)$row['timeframe'],
        'target_amount' => (string)$row['target_amount'],
        'current_amount' => (string)$row['current_amount'],
        'start_time' => (int)$row['start_time'],
        'end_time' => (int)$row['end_time'],
        'status' => (string)$row['status'],
        'splits_json' => (string)$row['splits_json'],
        'updated_at' => (int)$row['updated_at'],
    ];
}, $rawTargets);

$cStmt = $pdo->prepare('SELECT COUNT(*) AS cnt FROM cloud_bet_ledger WHERE device_uuid = :uuid');
$cStmt->execute([':uuid' => $deviceUuid]);
$ledgerCount = (int)($cStmt->fetch()['cnt'] ?? 0);

Response::json([
    'ok' => true,
    'strategies' => $strategies,
    'targets' => $targets,
    'ledger_count' => $ledgerCount,
]);
