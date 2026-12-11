<?php
declare(strict_types=1);

$pdo = Database::connection();
Auth::requireAuthenticatedDevice($pdo);

$currentVersion = trim((string)($_GET['current_version'] ?? ''));
$appVersionCode = max(1, (int)($_GET['app_version_code'] ?? 1));

$stmt = $pdo->prepare(
    'SELECT config_version, sha256_hash, payload_json FROM ota_selectors ' .
    'WHERE is_active = 1 AND min_app_version_code <= :code ORDER BY id DESC LIMIT 1'
);
$stmt->execute([':code' => $appVersionCode]);
$row = $stmt->fetch();

if (!$row || $row['config_version'] === $currentVersion) {
    Response::json([
        'ok' => true,
        'has_update' => false,
        'config_version' => $row['config_version'] ?? $currentVersion,
    ]);
}

Response::json([
    'ok' => true,
    'has_update' => true,
    'config_version' => $row['config_version'],
    'sha256' => $row['sha256_hash'],
    'payload_json' => $row['payload_json'],
]);
