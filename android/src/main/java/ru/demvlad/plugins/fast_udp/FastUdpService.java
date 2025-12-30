package ru.demvlad.plugins.fast_udp;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.util.Log;

import androidx.core.app.NotificationCompat;

import java.util.Map;
import java.util.HashMap;

public class FastUdpService extends Service {
    private static final String TAG = "FastUdpService";
    private static final int NOTIFICATION_ID = 1001;
    private static final String CHANNEL_ID = "fast_udp_channel";
    private static final String CHANNEL_NAME = "MAVLink Telemetry";

    // Константы по умолчанию
    private static final String DEFAULT_CHANNEL_ID = "fast_udp_channel";
    private static final String DEFAULT_CHANNEL_NAME = "MAVLink Telemetry";
    private static final String DEFAULT_TITLE = "🚀 FastUDP Receiver";
    private static final String DEFAULT_TEXT = "Прием MAVLink телеметрии...";
    private static final String DEFAULT_ICON = "ic_default";

    // Текущие настройки
    private String channelId = DEFAULT_CHANNEL_ID;
    private String channelName = DEFAULT_CHANNEL_NAME;
    private String notificationTitle = DEFAULT_TITLE;
    private String notificationText = DEFAULT_TEXT;
    private String notificationIcon = DEFAULT_ICON;

    private static boolean isServiceRunning = false;
    private NotificationManager notificationManager;

    // ДОБАВЛЕНО: Lock'и для предотвращения сна
    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;

    @Override
    public void onCreate() {
        super.onCreate();
        Log.d(TAG, "FastUdpService onCreate()");

        notificationManager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);

        if (notificationManager == null) {
            Log.e(TAG, "❌ NotificationManager не доступен!");
        } else {
            Log.d(TAG, "✅ NotificationManager получен");
        }

        if (isServiceRunning) {
            Log.w(TAG, "⚠️ Сервис уже запущен! Останавливаем дубликат...");
            stopSelf();
            return;
        }

        isServiceRunning = true;
        Log.d(TAG, "✅ FastUdpService успешно создан");

        initializeLocks();
    }

    // ДОБАВЛЕННЫЙ МЕТОД: Инициализация lock'ов
    private void initializeLocks() {
        try {
            Log.d(TAG, "Инициализация lock'ов для предотвращения сна...");

            // 1. WakeLock для предотвращения сна CPU
            PowerManager powerManager = (PowerManager) getApplicationContext()
                    .getSystemService(Context.POWER_SERVICE);

            if (powerManager != null) {
                wakeLock = powerManager.newWakeLock(
                    PowerManager.PARTIAL_WAKE_LOCK |
                    PowerManager.ACQUIRE_CAUSES_WAKEUP |
                    PowerManager.ON_AFTER_RELEASE,
                    "FastUdpService::WakeLock"
                );
                wakeLock.setReferenceCounted(false); // Важно: не использовать reference counting
                wakeLock.acquire();
                Log.d(TAG, "✅ WakeLock acquired (PARTIAL_WAKE_LOCK)");
            } else {
                Log.e(TAG, "❌ PowerManager не доступен");
            }

            // 2. WifiLock для предотвращения сна Wi-Fi
            WifiManager wifiManager = (WifiManager) getApplicationContext()
                    .getSystemService(Context.WIFI_SERVICE);

            if (wifiManager != null) {
                wifiLock = wifiManager.createWifiLock(
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF,
                    "FastUdpService::WifiLock"
                );
                wifiLock.setReferenceCounted(false); // Важно
                wifiLock.acquire();
                Log.d(TAG, "✅ WifiLock acquired (WIFI_MODE_FULL_HIGH_PERF)");
            } else {
                Log.e(TAG, "❌ WifiManager не доступен");
            }

        } catch (SecurityException e) {
            Log.e(TAG, "❌ SecurityException при создании lock'ов: " + e.getMessage());
            Log.e(TAG, "Проверьте разрешения в манифесте!");
        } catch (Exception e) {
            Log.e(TAG, "❌ Ошибка при создании lock'ов: " + e.getMessage(), e);
        }
    }

    // ДОБАВЛЕННЫЙ МЕТОД: Освобождение lock'ов
    private void releaseLocks() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) {
                wakeLock.release();
                Log.d(TAG, "✅ WakeLock released");
            }

            if (wifiLock != null && wifiLock.isHeld()) {
                wifiLock.release();
                Log.d(TAG, "✅ WifiLock released");
            }
        } catch (Exception e) {
            Log.e(TAG, "❌ Ошибка при освобождении lock'ов", e);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        Log.d(TAG, "FastUdpService onStartCommand() flags: " + flags + ", startId: " + startId);

        if (!isServiceRunning) {
            Log.w(TAG, "⚠️ Сервис не создан, но получил onStartCommand. Останавливаем...");
            stopSelf();
            return START_NOT_STICKY;
        }

        // Проверяем действие intent
        if (intent != null) {
            String action = intent.getAction();
            
            if ("UPDATE_NOTIFICATION".equals(action)) {
                // Обновляем уведомление
                handleUpdateNotification(intent);
                return START_STICKY;
            }
            
            // Обычная инициализация при запуске сервиса
            handleInitialization(intent);
        }

        // Показываем уведомление
        showNotification();

        return START_STICKY;
    }
    
    /**
     * Обрабатывает инициализацию при запуске сервиса
     */
    private void handleInitialization(Intent intent) {
        notificationTitle = intent.getStringExtra("notificationTitle");
        if (notificationTitle == null) notificationTitle = DEFAULT_TITLE;

        notificationText = intent.getStringExtra("notificationText");
        if (notificationText == null) notificationText = DEFAULT_TEXT;

        notificationIcon = intent.getStringExtra("notificationIcon");
        if (notificationIcon == null) notificationIcon = DEFAULT_ICON;

        channelId = intent.getStringExtra("channelId");
        if (channelId == null) channelId = DEFAULT_CHANNEL_ID;

        channelName = intent.getStringExtra("channelName");
        if (channelName == null) channelName = DEFAULT_CHANNEL_NAME;

        Log.d(TAG, String.format("📱 Получены настройки: title='%s', text='%s', icon='%s'",
            notificationTitle, notificationText, notificationIcon));

        // Проверяем, есть ли канал уведомлений
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (notificationManager != null) {
                NotificationChannel channel = notificationManager.getNotificationChannel(channelId);
                if (channel == null) {
                    Log.d(TAG, "📱 Канал уведомлений не найден, создаем новый: " + channelId);
                    createNotificationChannel();
                } else {
                    Log.d(TAG, "✅ Канал уведомлений найден: " + channelId);
                }
            }
        }
    }
    
    /**
     * Обрабатывает обновление уведомления
     */
    private void handleUpdateNotification(Intent intent) {
        Log.d(TAG, "📱 Получен запрос на обновление уведомления");
        
        String newTitle = intent.getStringExtra("notificationTitle");
        String newText = intent.getStringExtra("notificationText");
        String newIcon = intent.getStringExtra("notificationIcon");
        
        boolean hasChanges = false;
        
        if (newTitle != null && !newTitle.equals(notificationTitle)) {
            notificationTitle = newTitle;
            hasChanges = true;
            Log.d(TAG, "📱 Обновлен заголовок: " + notificationTitle);
        }
        
        if (newText != null && !newText.equals(notificationText)) {
            notificationText = newText;
            hasChanges = true;
            Log.d(TAG, "📱 Обновлен текст: " + notificationText);
        }
        
        if (newIcon != null && !newIcon.equals(notificationIcon)) {
            notificationIcon = newIcon;
            hasChanges = true;
            Log.d(TAG, "📱 Обновлена иконка: " + notificationIcon);
        }
        
        if (hasChanges) {
            // Обновляем уведомление
            showNotification();
            Log.d(TAG, "✅ Уведомление успешно обновлено");
        } else {
            Log.d(TAG, "📱 Нет изменений для обновления");
        }
    }

    private void showNotification() {
        try {
            Notification notification = createNotification();
            
            // Обновляем уведомление
            startForeground(NOTIFICATION_ID, notification);
            Log.d(TAG, "✅ Уведомление обновлено с ID: " + NOTIFICATION_ID);
            
            // Также обновляем через notificationManager для надежности
            if (notificationManager != null) {
                notificationManager.notify(NOTIFICATION_ID, notification);
            }

        } catch (SecurityException e) {
            Log.e(TAG, "❌ SecurityException: " + e.getMessage());
        } catch (Exception e) {
            Log.e(TAG, "❌ Ошибка при показе уведомления: " + e.getMessage(), e);
        }
    }

    private void createNotificationChannel() {
        // Для Android 8.0+ обязателен канал уведомлений
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                Log.d(TAG, String.format("Создаем канал уведомлений: id='%s', name='%s'",
                    channelId, channelName));

                NotificationChannel channel = new NotificationChannel(
                    channelId,
                    channelName,
                    NotificationManager.IMPORTANCE_HIGH
                );

                channel.setDescription("Прием MAVLink телеметрии в реальном времени");
                channel.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
                channel.setShowBadge(false);
                channel.enableLights(true);
                channel.setLightColor(0xFF0000FF);
                channel.enableVibration(true);
                channel.setVibrationPattern(new long[]{0, 100});

                if (notificationManager != null) {
                    notificationManager.createNotificationChannel(channel);
                    Log.d(TAG, "✅ Канал уведомлений создан: " + channelId);
                }
            } catch (Exception e) {
                Log.e(TAG, "❌ Ошибка при создании канала уведомлений", e);
            }
        } else {
            Log.d(TAG, "Android версия ниже 8.0 (" + Build.VERSION.SDK_INT + "), канал не требуется");
        }
    }

    private Notification createNotification() {
        int smallIcon = resolveIconResource(notificationIcon);

        Log.d(TAG, String.format("📱 Создаем уведомление: icon='%s' (resource=%d)",
            notificationIcon, smallIcon));

        // Создаем уведомление
        NotificationCompat.Builder builder = new NotificationCompat.Builder(this, channelId)
                .setContentTitle(notificationTitle)
                .setContentText(notificationText)
                .setSmallIcon(smallIcon)
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_SERVICE)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setAutoCancel(false)
                .setWhen(System.currentTimeMillis());

        // Пытаемся добавить большую иконку
        try {
            builder.setLargeIcon(android.graphics.BitmapFactory.decodeResource(
                getResources(), smallIcon));
        } catch (Exception e) {
            Log.w(TAG, "Не удалось установить большую иконку: " + e.getMessage());
        }

        // Добавляем действие для открытия приложения
        Intent appIntent = getPackageManager().getLaunchIntentForPackage(getPackageName());
        if (appIntent != null) {
            android.app.PendingIntent pendingIntent = android.app.PendingIntent.getActivity(
                this, 0, appIntent,
                android.app.PendingIntent.FLAG_UPDATE_CURRENT | android.app.PendingIntent.FLAG_IMMUTABLE);
            builder.setContentIntent(pendingIntent);
        }

        return builder.build();
    }

    /**
     * Решает ресурс иконки по имени
     */
    private int resolveIconResource(String iconName) {
        // Пробуем найти пользовательскую иконку
        int iconResource = getResources().getIdentifier(
            iconName,
            "drawable",
            getPackageName()
        );

        if (iconResource != 0) {
            Log.d(TAG, "✅ Найдена пользовательская иконка: " + iconName + " (resource=" + iconResource + ")");
            return iconResource;
        }

        // Если не нашли, пробуем стандартные иконки
        Map<String, Integer> defaultIcons = new HashMap<>();
        defaultIcons.put("ic_default", android.R.drawable.ic_dialog_info);
        defaultIcons.put("ic_drone", android.R.drawable.ic_menu_mylocation);
        defaultIcons.put("ic_telemetry", android.R.drawable.ic_menu_compass);
        defaultIcons.put("ic_satellite", android.R.drawable.ic_menu_mapmode);
        defaultIcons.put("ic_warning", android.R.drawable.ic_dialog_alert);

        Integer defaultIcon = defaultIcons.get(iconName);
        if (defaultIcon != null) {
            Log.d(TAG, "✅ Используем системную иконку: " + iconName);
            return defaultIcon;
        }

        // Иконка приложения как запасной вариант
        try {
            int appIcon = getApplicationInfo().icon;
            if (appIcon != 0) {
                Log.d(TAG, "✅ Используем иконку приложения: " + appIcon);
                return appIcon;
            }
        } catch (Exception e) {
            Log.w(TAG, "⚠️ Не удалось получить иконку приложения: " + e.getMessage());
        }

        // Последний вариант
        Log.d(TAG, "⚠️ Иконка не найдена, используем стандартную");
        return android.R.drawable.ic_dialog_info;
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        Log.d(TAG, "FastUdpService onDestroy()");

        // ДОБАВЛЕНО: Освобождаем lock'и ПЕРЕД остановкой
        releaseLocks();

        isServiceRunning = false;

        try {
            // Убираем уведомление
            if (notificationManager != null) {
                notificationManager.cancel(NOTIFICATION_ID);
                Log.d(TAG, "✅ Уведомление удалено");
            }

            stopForeground(true);
            Log.d(TAG, "✅ Foreground Service остановлен");
        } catch (Exception e) {
            Log.e(TAG, "❌ Ошибка при остановке", e);
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}