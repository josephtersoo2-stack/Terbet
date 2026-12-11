<?php
declare(strict_types=1);

final class Auth
{
    public static function hashToken(string $plainToken): string
    {
        $pepper = Database::config()['SERVER_PEPPER'] ?? '';
        return hash('sha256', $plainToken . $pepper);
    }

    public static function requireAuthenticatedDevice(PDO $pdo): array
    {
        $authHeader = $_SERVER['HTTP_AUTHORIZATION'] ?? $_SERVER['REDIRECT_HTTP_AUTHORIZATION'] ?? '';
        $deviceUuid = trim($_SERVER['HTTP_X_DEVICE_UUID'] ?? '');

        if (!preg_match('/^Bearer\s+([A-Za-z0-9\-_]{32,128})$/', $authHeader, $matches) || $deviceUuid === '') {
            Response::error('Unauthorized: missing Bearer token or device UUID', 401);
        }

        $plainToken = $matches[1];
        $expectedHash = self::hashToken($plainToken);

        $stmt = $pdo->prepare(
            'SELECT user_id, device_uuid, api_token_hash, is_active FROM users WHERE device_uuid = :uuid LIMIT 1'
        );
        $stmt->execute([':uuid' => $deviceUuid]);
        $user = $stmt->fetch();

        if (!$user || (int)$user['is_active'] !== 1 || !hash_equals((string)$user['api_token_hash'], $expectedHash)) {
            Response::error('Unauthorized: invalid device credentials', 401);
        }

        RateLimiter::enforce($pdo, 'dev:' . $deviceUuid, 60, 300);

        $touch = $pdo->prepare('UPDATE users SET last_active = CURRENT_TIMESTAMP WHERE user_id = :uid');
        $touch->execute([':uid' => $user['user_id']]);

        return $user;
    }
}
