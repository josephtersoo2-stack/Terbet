<?php
declare(strict_types=1);

/**
 * POST /terbet-api/v1/ai/decide
 * Authenticated LLM Autopilot decision proxy.
 *
 * Security guarantees:
 * - Requires valid Bearer token + X-Device-UUID header.
 * - Enforces per-device daily cap of 200 requests / 24h via api_rate_limits.
 * - Attaches server-side LLM_API_KEY from server/config/env.php (never bundled in APK).
 * - Validates and allowlists output strictly to KEEP_CURRENT, SWITCH_TAB, PAUSE_GAME, RESUME_GAME.
 */
$pdo = Database::connection();
$device = Auth::requireAuthenticatedDevice($pdo);

RateLimiter::enforce($pdo, 'ai_decide_' . $device['device_uuid'], 200, 86400);

$rawInput = file_get_contents('php://input');
$snapshot = json_decode($rawInput ?: '', true);
if (!is_array($snapshot) || empty($snapshot['activeTabId'])) {
    Response::error('Invalid AutopilotSnapshot payload', 400);
}

$activeTabId = (string)$snapshot['activeTabId'];
$allowedCommands = ['KEEP_CURRENT', 'SWITCH_TAB', 'PAUSE_GAME', 'RESUME_GAME'];

$envFile = __DIR__ . '/../../config/env.php';
$env = file_exists($envFile) ? require $envFile : [];
$llmUrl = trim((string)($env['LLM_API_URL'] ?? ''));
$llmKey = trim((string)($env['LLM_API_KEY'] ?? ''));
$llmModel = trim((string)($env['LLM_MODEL'] ?? 'gpt-4o-mini'));

// Deterministic fallback if server-side LLM credentials have not been configured yet
if ($llmUrl === '' || $llmKey === '' || str_contains($llmKey, 'REPLACE_WITH')) {
    Response::json([
        'command' => 'KEEP_CURRENT',
        'targetTabId' => $activeTabId,
        'reason' => 'Server LLM key not configured — holding current tab safely'
    ]);
}

$systemPrompt = 'You are the TerBet Autopilot Portfolio Router. '
    . 'You MUST reply with ONLY a JSON object: {"command":"KEEP_CURRENT|SWITCH_TAB|PAUSE_GAME|RESUME_GAME","targetTabId":"<tabId>","reason":"<short reason>"}. '
    . 'Never suggest changing stakes, maxSteps, lossMultiplier, or stopLoss. '
    . 'Never return SWITCH_TAB if activeHasPendingBet is true or activeCurrentStep > 1.';

$requestPayload = json_encode([
    'model' => $llmModel,
    'temperature' => 0.1,
    'response_format' => ['type' => 'json_object'],
    'messages' => [
        ['role' => 'system', 'content' => $systemPrompt],
        ['role' => 'user', 'content' => json_encode($snapshot)]
    ]
], JSON_UNESCAPED_SLASHES);

$ch = curl_init($llmUrl);
curl_setopt_array($ch, [
    CURLOPT_POST => true,
    CURLOPT_RETURNTRANSFER => true,
    CURLOPT_TIMEOUT => 4,
    CURLOPT_CONNECTTIMEOUT => 2,
    CURLOPT_HTTPHEADER => [
        'Content-Type: application/json',
        'Authorization: Bearer ' . $llmKey
    ],
    CURLOPT_POSTFIELDS => $requestPayload,
]);

$responseBody = curl_exec($ch);
$httpCode = (int)curl_getinfo($ch, CURLINFO_HTTP_CODE);
curl_close($ch);

if ($responseBody === false || $httpCode < 200 || $httpCode >= 300) {
    Response::json([
        'command' => 'KEEP_CURRENT',
        'targetTabId' => $activeTabId,
        'reason' => 'Upstream LLM unavailable — safe fallback'
    ]);
}

$decoded = json_decode($responseBody, true);
$content = $decoded['choices'][0]['message']['content'] ?? '';
$action = json_decode((string)$content, true);

if (!is_array($action) || !in_array(strtoupper((string)($action['command'] ?? '')), $allowedCommands, true)) {
    Response::json([
        'command' => 'KEEP_CURRENT',
        'targetTabId' => $activeTabId,
        'reason' => 'Upstream LLM returned non-allowlisted command — safe fallback'
    ]);
}

$command = strtoupper((string)$action['command']);
$targetTabId = isset($action['targetTabId']) && is_string($action['targetTabId']) && $action['targetTabId'] !== ''
    ? $action['targetTabId']
    : $activeTabId;
$reason = substr((string)($action['reason'] ?? 'AI portfolio evaluation'), 0, 180);

Response::json([
    'command' => $command,
    'targetTabId' => $targetTabId,
    'reason' => $reason
]);
