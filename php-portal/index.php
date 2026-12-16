<?php
require_once __DIR__ . '/config.php';

if ($_SERVER['REQUEST_METHOD'] === 'POST') {
    $action = $_POST['action'] ?? '';

    if ($action === 'login') {
        $email = filter_var(trim($_POST['gmail'] ?? ''), FILTER_VALIDATE_EMAIL);
        if ($email && str_ends_with(strtolower($email), '@gmail.com')) {
            $_SESSION['user_email'] = strtolower($email);
            $userKey = gmail_to_key($_SESSION['user_email']);
            firebase_request("users/$userKey/profile", 'PUT', [
                'email' => $_SESSION['user_email'],
                'updated_at' => gmdate('c')
            ]);
        } else {
            $error = "Please enter a valid @gmail.com address.";
        }
    } elseif ($action === 'logout') {
        session_destroy();
        header("Location: index.php");
        exit;
    } elseif ($action === 'add_device' && !empty($_SESSION['user_email'])) {
        $userKey = gmail_to_key($_SESSION['user_email']);
        $rawId = preg_replace('/[^A-Za-z0-9_-]/', '_', trim($_POST['device_id'] ?? ''));
        $label = trim($_POST['label'] ?? '');
        if ($rawId !== '') {
            firebase_request("users/$userKey/devices/$rawId", 'PUT', [
                'device_id' => $rawId,
                'owner_gmail' => $_SESSION['user_email'],
                'label' => $label !== '' ? $label : $rawId,
                'created_at' => gmdate('c')
            ]);
        }
    } elseif ($action === 'delete_device' && !empty($_SESSION['user_email'])) {
        $userKey = gmail_to_key($_SESSION['user_email']);
        $delId = preg_replace('/[^A-Za-z0-9_-]/', '_', trim($_POST['device_id'] ?? ''));
        if ($delId !== '') {
            firebase_request("users/$userKey/devices/$delId", 'DELETE');
        }
    }

    header("Location: index.php");
    exit;
}

$userEmail = $_SESSION['user_email'] ?? null;
$devices = [];
if ($userEmail) {
    $userKey = gmail_to_key($userEmail);
    $res = firebase_request("users/$userKey/devices", 'GET');
    if ($res['ok'] && is_array($res['data'])) {
        $devices = $res['data'];
    }
}
?>
<!DOCTYPE html>
<html lang="en">
<head>
    <meta charset="UTF-8">
    <meta name="viewport" content="width=device-width, initial-scale=1.0">
    <title>Nexus Remote — Gmail Device Manager</title>
    <script src="https://cdn.tailwindcss.com"></script>
</head>
<body class="bg-slate-950 text-slate-100 min-h-screen font-mono p-6">
    <div class="max-w-3xl mx-auto space-y-6">
        <div class="flex items-center justify-between border-b border-slate-800 pb-4">
            <h1 class="text-xl font-bold text-cyan-400">NEXUS-REMOTE // GMAIL DEVICE PORTAL</h1>
            <?php if ($userEmail): ?>
                <form method="POST" class="flex items-center gap-3">
                    <span class="text-xs text-slate-300"><?= htmlspecialchars($userEmail) ?></span>
                    <input type="hidden" name="action" value="logout">
                    <button class="px-3 py-1 text-xs bg-rose-950 text-rose-300 border border-rose-800 rounded">Logout</button>
                </form>
            <?php endif; ?>
        </div>

        <?php if (!empty($error)): ?>
            <div class="p-3 rounded bg-rose-950/70 border border-rose-700 text-rose-300 text-xs"><?= htmlspecialchars($error) ?></div>
        <?php endif; ?>

        <?php if (!$userEmail): ?>
            <form method="POST" class="bg-slate-900 border border-slate-800 rounded-xl p-6 space-y-4">
                <h2 class="text-sm font-bold text-slate-200">Sign In with Gmail</h2>
                <input type="hidden" name="action" value="login">
                <input type="email" name="gmail" required placeholder="yourname@gmail.com"
                       class="w-full bg-slate-950 border border-slate-700 rounded px-3 py-2 text-sm text-slate-100">
                <button type="submit" class="px-4 py-2 bg-cyan-500 hover:bg-cyan-400 text-slate-950 font-bold text-xs rounded">
                    Continue with Gmail
                </button>
            </form>
        <?php else: ?>
            <form method="POST" class="bg-slate-900 border border-slate-800 rounded-xl p-5 grid grid-cols-1 sm:grid-cols-3 gap-3">
                <input type="hidden" name="action" value="add_device">
                <input type="text" name="device_id" required placeholder="Device ID (e.g. phone_1)"
                       class="bg-slate-950 border border-slate-700 rounded px-3 py-2 text-xs text-slate-100">
                <input type="text" name="label" placeholder="Phone Name (optional)"
                       class="bg-slate-950 border border-slate-700 rounded px-3 py-2 text-xs text-slate-100">
                <button type="submit" class="bg-cyan-500 hover:bg-cyan-400 text-slate-950 font-bold text-xs rounded px-4 py-2">
                    + Create Device ID
                </button>
            </form>

            <div class="bg-slate-900 border border-slate-800 rounded-xl overflow-hidden">
                <table class="w-full text-left text-xs">
                    <thead class="bg-slate-950 text-slate-400 border-b border-slate-800">
                        <tr>
                            <th class="p-3">Device ID</th>
                            <th class="p-3">Label</th>
                            <th class="p-3 text-right">Actions</th>
                        </tr>
                    </thead>
                    <tbody class="divide-y divide-slate-800">
                        <?php if (empty($devices)): ?>
                            <tr><td colspan="3" class="p-4 text-center text-slate-500">No Device IDs created yet for <?= htmlspecialchars($userEmail) ?>.</td></tr>
                        <?php else: ?>
                            <?php foreach ($devices as $devId => $dev): ?>
                                <tr>
                                    <td class="p-3 font-bold text-cyan-400"><?= htmlspecialchars((string)$devId) ?></td>
                                    <td class="p-3 text-slate-300"><?= htmlspecialchars((string)($dev['label'] ?? $devId)) ?></td>
                                    <td class="p-3 text-right flex items-center justify-end gap-2">
                                        <a href="<?= htmlspecialchars(DASHBOARD_URL) ?>?device=<?= urlencode((string)$devId) ?>&user=<?= urlencode($userEmail) ?>"
                                           target="_blank"
                                           class="px-3 py-1 bg-emerald-950 text-emerald-400 border border-emerald-700 rounded hover:bg-emerald-900">
                                            Open Stream
                                        </a>
                                        <form method="POST" class="inline">
                                            <input type="hidden" name="action" value="delete_device">
                                            <input type="hidden" name="device_id" value="<?= htmlspecialchars((string)$devId) ?>">
                                            <button class="px-2.5 py-1 bg-rose-950 text-rose-400 border border-rose-800 rounded hover:bg-rose-900">
                                                Delete
                                            </button>
                                        </form>
                                    </td>
                                </tr>
                            <?php endforeach; ?>
                        <?php endif; ?>
                    </tbody>
                </table>
            </div>
        <?php endif; ?>
    </div>
</body>
</html>