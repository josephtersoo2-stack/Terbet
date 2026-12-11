<?php
declare(strict_types=1);

final class RateLimiter
{
    public static function enforce(PDO $pdo, string $rateKey, int $maxRequests = 60, int $windowSeconds = 300): void
    {
        $now = time();
        $stmt = $pdo->prepare('SELECT request_count, window_start FROM api_rate_limits WHERE rate_key = :rk LIMIT 1');
        $stmt->execute([':rk' => $rateKey]);
        $row = $stmt->fetch();

        if (!$row) {
            $ins = $pdo->prepare(
                'INSERT INTO api_rate_limits (rate_key, request_count, window_start) VALUES (:rk, 1, :ws) ' .
                'ON DUPLICATE KEY UPDATE request_count = 1, window_start = :ws2'
            );
            $ins->execute([':rk' => $rateKey, ':ws' => $now, ':ws2' => $now]);
            return;
        }

        $windowStart = (int)$row['window_start'];
        $count = (int)$row['request_count'];

        if (($now - $windowStart) >= $windowSeconds) {
            $reset = $pdo->prepare(
                'UPDATE api_rate_limits SET request_count = 1, window_start = :ws WHERE rate_key = :rk'
            );
            $reset->execute([':ws' => $now, ':rk' => $rateKey]);
            return;
        }

        if ($count >= $maxRequests) {
            Response::error('Rate limit exceeded. Retry shortly.', 429);
        }

        $inc = $pdo->prepare(
            'UPDATE api_rate_limits SET request_count = request_count + 1 WHERE rate_key = :rk'
        );
        $inc->execute([':rk' => $rateKey]);
    }
}
