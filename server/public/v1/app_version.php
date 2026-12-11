<?php
declare(strict_types=1);

$pdo = Database::connection();
Auth::requireAuthenticatedDevice($pdo);

$currentCode = max(1, (int)($_GET['current_code'] ?? 1));

$stmt = $pdo->query(
    'SELECT version_code, version_name, apk_download_url, apk_sha256, is_mandatory, changelog ' .
    'FROM app_releases ORDER BY version_code DESC LIMIT 1'
);
$latest = $stmt->fetch();

if (!$latest) {
    Response::json([
        'ok' => true,
        'has_update' => false,
        'latest_version_code' => $currentCode,
        'version_name' => '1.0.0',
        'is_mandatory' => false,
    ]);
}

$latestCode = (int)$latest['version_code'];
Response::json([
    'ok' => true,
    'has_update' => $latestCode > $currentCode,
    'latest_version_code' => $latestCode,
    'version_name' => (string)$latest['version_name'],
    'download_url' => (string)$latest['apk_download_url'],
    'sha256' => (string)$latest['apk_sha256'],
    'is_mandatory' => ((int)$latest['is_mandatory']) === 1,
    'changelog' => (string)($latest['changelog'] ?? ''),
]);
