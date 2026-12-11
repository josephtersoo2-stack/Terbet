<?php
declare(strict_types=1);

$pdo = Database::connection();
$ip = $_SERVER['REMOTE_ADDR'] ?? 'unknown';
RateLimiter::enforce($pdo, 'reg:' . $ip, 15, 300);

$body = Response::readJsonBody();
$deviceUuid = trim((string)($body['device_uuid'] ?? ''));
$appVersion = trim((string)($body['app_version'] ?? '1.0.0'));
$deviceModel = trim((string)($body['device_model'] ?? ''));
$androidVersion = trim((string)($body['android_version'] ?? ''));
$providedKey = (string)($body['provisioning_key'] ?? '');

$expectedKey = (string)(Database::config()['PROVISIONING_KEY'] ?? '');
if ($expectedKey === '' || !hash_equals($expectedKey, $providedKey)) {
    Response::error('Invalid provisioning key', 403);
}

if (!preg_match('/^[A-Za-z0-9\-]{8,64}$/', $deviceUuid)) {
    Response::error('Invalid device_uuid format', 400);
}

$plainToken = bin2hex(random_bytes(32));
$tokenHash = Auth::hashToken($plainToken);

$stmt = $pdo->prepare(
    'INSERT INTO users (device_uuid, api_token_hash, device_model, android_version, app_version, is_active) ' .
    'VALUES (:uuid, :hash, :model, :aver, :appver, 1) ' .
    'ON DUPLICATE KEY UPDATE api_token_hash = VALUES(api_token_hash), device_model = VALUES(device_model), ' .
    'android_version = VALUES(android_version), app_version = VALUES(app_version), last_active = CURRENT_TIMESTAMP'
);
$stmt->execute([
    ':uuid' => $deviceUuid,
    ':hash' => $tokenHash,
    ':model' => substr($deviceModel, 0, 128),
    ':aver' => substr($androidVersion, 0, 32),
    ':appver' => substr($appVersion, 0, 16),
]);

Response::json([
    'ok' => true,
    'api_token' => $plainToken,
    'server_time' => time(),
]);
