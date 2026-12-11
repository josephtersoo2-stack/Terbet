<?php
declare(strict_types=1);

$pdo = Database::connection();
$user = Auth::requireAuthenticatedDevice($pdo);
$body = Response::readJsonBody();

$errorType = substr(trim((string)($body['error_type'] ?? 'CRASH')), 0, 64);
$providerId = isset($body['provider_id']) ? substr(trim((string)$body['provider_id']), 0, 32) : null;
$gameId = isset($body['game_id']) ? substr(trim((string)$body['game_id']), 0, 32) : null;
$appVersion = substr(trim((string)($body['app_version'] ?? '1.0.0')), 0, 16);
$details = substr((string)($body['details'] ?? ''), 0, 8000);

$stmt = $pdo->prepare(
    'INSERT INTO system_exceptions (device_uuid, error_type, provider_id, game_id, app_version, details) ' .
    'VALUES (:uuid, :etype, :prov, :game, :aver, :details)'
);
$stmt->execute([
    ':uuid' => (string)$user['device_uuid'],
    ':etype' => $errorType,
    ':prov' => $providerId,
    ':game' => $gameId,
    ':aver' => $appVersion,
    ':details' => $details,
]);

Response::json([
    'ok' => true,
    'log_id' => (int)$pdo->lastInsertId(),
]);
