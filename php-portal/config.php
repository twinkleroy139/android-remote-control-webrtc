<?php
if (session_status() === PHP_SESSION_NONE) {
    session_start();
}

// Replace with your Firebase Realtime Database URL (no trailing slash)
define('FIREBASE_DB_URL', 'https://nexus-remote-default-rtdb.firebaseio.com');

// Your live Render web dashboard URL
define('DASHBOARD_URL', 'https://android-remote-control-dashboard.onrender.com');

function gmail_to_key(string $email): string {
    $clean = strtolower(trim($email));
    return preg_replace('/[^a-z0-9_-]/', '_', $clean);
}

function firebase_request(string $path, string $method = 'GET', $data = null): array {
    $url = FIREBASE_DB_URL . '/' . ltrim($path, '/') . '.json';
    $ch = curl_init($url);
    curl_setopt($ch, CURLOPT_RETURNTRANSFER, true);
    curl_setopt($ch, CURLOPT_CUSTOMREQUEST, $method);
    curl_setopt($ch, CURLOPT_TIMEOUT, 8);
    curl_setopt($ch, CURLOPT_HTTPHEADER, ['Content-Type: application/json']);

    if ($data !== null) {
        curl_setopt($ch, CURLOPT_POSTFIELDS, json_encode($data));
    }

    $raw = curl_exec($ch);
    $err = curl_error($ch);
    $code = curl_getinfo($ch, CURLINFO_HTTP_CODE);
    curl_close($ch);

    if ($err || $code < 200 || $code >= 300) {
        return ['ok' => false, 'error' => $err ?: "HTTP $code", 'data' => null];
    }

    $decoded = json_decode($raw, true);
    return ['ok' => true, 'error' => null, 'data' => is_array($decoded) ? $decoded : []];
}