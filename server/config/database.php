<?php
declare(strict_types=1);

final class Database
{
    private static ?PDO $pdo = null;
    private static ?array $config = null;

    public static function config(): array
    {
        if (self::$config === null) {
            $path = __DIR__ . '/env.php';
            if (!is_file($path)) {
                http_response_code(500);
                header('Content-Type: application/json; charset=utf-8');
                echo json_encode(['ok' => false, 'error' => 'Server configuration missing (env.php)']);
                exit;
            }
            self::$config = require $path;
        }
        return self::$config;
    }

    public static function connection(): PDO
    {
        if (self::$pdo === null) {
            $cfg = self::config();
            $dsn = sprintf(
                'mysql:host=%s;port=%s;dbname=%s;charset=utf8mb4',
                $cfg['DB_HOST'],
                $cfg['DB_PORT'] ?? '3306',
                $cfg['DB_NAME']
            );
            self::$pdo = new PDO($dsn, $cfg['DB_USER'], $cfg['DB_PASS'], [
                PDO::ATTR_ERRMODE => PDO::ERRMODE_EXCEPTION,
                PDO::ATTR_DEFAULT_FETCH_MODE => PDO::FETCH_ASSOC,
                PDO::ATTR_EMULATE_PREPARES => false,
            ]);
        }
        return self::$pdo;
    }
}
