<?php
declare(strict_types=1);

require_once __DIR__ . '/../../config/database.php';
require_once __DIR__ . '/../../src/Response.php';
require_once __DIR__ . '/../../src/RateLimiter.php';
require_once __DIR__ . '/../../src/Auth.php';

$method = $_SERVER['REQUEST_METHOD'] ?? 'GET';
$route = trim($_GET['route'] ?? '', '/');

switch ("$method:$route") {
    case 'POST:auth/register':
        require __DIR__ . '/auth_register.php';
        break;
    case 'POST:sync/batch':
        require __DIR__ . '/sync_batch.php';
        break;
    case 'GET:sync/restore':
        require __DIR__ . '/sync_restore.php';
        break;
    case 'GET:selectors/latest':
        require __DIR__ . '/selectors_latest.php';
        break;
    case 'GET:app/version':
        require __DIR__ . '/app_version.php';
        break;
    case 'POST:logs/exception':
        require __DIR__ . '/logs_exception.php';
        break;
    case 'POST:ai/decide':
        require __DIR__ . '/ai_decide.php';
        break;
    default:
        Response::error('Endpoint not found', 404);
}
