<?php
declare(strict_types=1);

/**
 * Copy this file to server/config/env.php on your cPanel server and fill in real credentials.
 * NEVER commit server/config/env.php to Git.
 */
return [
    'DB_HOST' => 'localhost',
    'DB_PORT' => '3306',
    'DB_NAME' => 'cpaneluser_terbet',
    'DB_USER' => 'cpaneluser_terbet_api',
    'DB_PASS' => 'REPLACE_WITH_STRONG_MYSQL_PASSWORD',

    // Random 64-char hex pepper for SHA-256 hashing of device Bearer tokens
    'SERVER_PEPPER' => 'REPLACE_WITH_64_CHAR_RANDOM_HEX_PEPPER',

    // Pre-shared provisioning key entered in TerBet Android Settings to authorize new devices
    'PROVISIONING_KEY' => 'REPLACE_WITH_PRIVATE_PROVISIONING_KEY',

    // Optional Phase 5 Autopilot LLM proxy credentials (kept strictly server-side, NEVER in APK)
    'LLM_API_URL' => 'https://api.openai.com/v1/chat/completions',
    'LLM_API_KEY' => 'REPLACE_WITH_SERVER_SIDE_LLM_API_KEY',
    'LLM_MODEL' => 'gpt-4o-mini',
];
