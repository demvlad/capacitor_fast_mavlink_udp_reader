package ru.demvlad.plugins.fast_udp;

import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;

import android.net.wifi.WifiManager;
import android.content.Context;
import android.os.PowerManager;
import android.content.Intent;
import android.os.Build;

import org.json.JSONException;
import android.util.Base64;

@CapacitorPlugin(name = "FastUdp")
public class FastUdpPlugin extends Plugin {
    private static final String TAG = "FastUdp";

    private DatagramSocket udpSocket;
    private final AtomicBoolean isRunning = new AtomicBoolean(false);
    private final AtomicBoolean isSocketCreated = new AtomicBoolean(false);
    private Thread readThread;
    private Handler mainHandler;

    // Настройки батчинга
    private static final int MAX_BATCH_SIZE = 1; // Отправляем по одному пакету
    private static final int BUFFER_SIZE = 65507;
    private static final int MAX_PACKET_SIZE = 1500; // Стандартный MTU для UDP
    
    // Пул буферов
    private final ConcurrentLinkedQueue<byte[]> bufferPool = new ConcurrentLinkedQueue<>();
    private static final int BUFFER_POOL_SIZE = 2; // Уменьшили до 2 буферов

    // Статистика
    private final AtomicLong totalPacketsReceived = new AtomicLong(0);
    private final AtomicLong totalPacketsSentToJs = new AtomicLong(0);
    private final AtomicLong totalMavlinkPackets = new AtomicLong(0);
    private volatile long frequencyStartTime = 0;
    private long lastBatchLogTime = 0;
    private int currentPort = 14550;

    private final AtomicLong totalBatchesSent = new AtomicLong(0);
    private volatile long lastBatchSentTime = 0;
    private volatile long minBatchInterval = Long.MAX_VALUE;
    private volatile long maxBatchInterval = 0;
    
    // Статистика пауз
    private volatile long lastPacketTime = 0;
    private volatile long maxGapDetectedOverall = 0;
    private volatile long minGapDetectedOverall = Long.MAX_VALUE;
    private final AtomicLong totalGapSum = new AtomicLong(0);
    private final AtomicLong gapCount = new AtomicLong(0);
    
    // Распределение пауз
    private final ConcurrentHashMap<Integer, Long> gapDistribution = new ConcurrentHashMap<>();
    
    // Для расчета текущей частоты
    private volatile long lastSecondStartTime = 0;
    private volatile long packetsInCurrentSecond = 0;
    private volatile double currentFrequency = 0.0;
    
    // Счетчик пакетов в секунду для расчета частоты
    private final AtomicLong[] packetCounters = new AtomicLong[10]; // Кольцевой буфер на 10 секунд
    private int currentCounterIndex = 0;

    private WifiManager.WifiLock wifiLock;
    private PowerManager.WakeLock wakeLock;
    
    private boolean isForegroundServiceRunning = false;
    
    // Оптимизация: предварительно созданный объект для копирования данных
    private ThreadLocal<byte[]> copyBuffer = ThreadLocal.withInitial(() -> new byte[MAX_PACKET_SIZE]);
    
    private static final String DEFAULT_CHANNEL_ID = "fast_udp_channel";
    private static final String DEFAULT_CHANNEL_NAME = "MAVLink Telemetry";
    private static final String DEFAULT_NOTIFICATION_TITLE = "🚀 FastUDP Receiver";
    private static final String DEFAULT_NOTIFICATION_TEXT = "Прием MAVLink телеметрии...";
    private static final String DEFAULT_ICON = "ic_default";
    
    // Текущие настройки уведомления
    private String notificationTitle = DEFAULT_NOTIFICATION_TITLE;
    private String notificationText = DEFAULT_NOTIFICATION_TEXT;
    private String notificationIcon = DEFAULT_ICON;
    private String notificationChannelId = DEFAULT_CHANNEL_ID;
    private String notificationChannelName = DEFAULT_CHANNEL_NAME;
    
    

    @Override
    public void load() {
        super.load();
        mainHandler = new Handler(Looper.getMainLooper());
        
        // Инициализация пула буферов
        initBufferPool();
        
        // Инициализация счетчиков частоты
        for (int i = 0; i < packetCounters.length; i++) {
            packetCounters[i] = new AtomicLong(0);
        }
        
        // Инициализируем распределение пауз
        initGapDistribution();

        initializeLocks();
        Log.d(TAG, "FastUdp plugin initialized with enhanced buffer management");
    }
    
    private void initBufferPool() {
        // Создаем минимальный пул буферов
        for (int i = 0; i < BUFFER_POOL_SIZE; i++) {
            bufferPool.offer(new byte[MAX_PACKET_SIZE]);
        }
        Log.d(TAG, "Buffer pool initialized with " + BUFFER_POOL_SIZE + " buffers");
    }
    
    private byte[] acquireBuffer() {
        byte[] buffer = bufferPool.poll();
        if (buffer == null) {
            // Если пул пуст, создаем новый буфер
            buffer = new byte[MAX_PACKET_SIZE];
        }
        return buffer;
    }
    
    private void releaseBuffer(byte[] buffer) {
        if (buffer != null && buffer.length == MAX_PACKET_SIZE) {
            // Возвращаем буфер в пул только если он правильного размера
            bufferPool.offer(buffer);
        }
    }
    
    private void initGapDistribution() {
        gapDistribution.put(10, 0L);   // 0-10ms
        gapDistribution.put(20, 0L);   // 11-20ms
        gapDistribution.put(50, 0L);   // 21-50ms
        gapDistribution.put(100, 0L);  // 51-100ms
        gapDistribution.put(200, 0L);  // 101-200ms
        gapDistribution.put(500, 0L);  // 201-500ms
        gapDistribution.put(1000, 0L); // 501-1000ms
        gapDistribution.put(9999, 0L); // >1000ms
    }
    
    private void updateGapDistribution(long gap) {
        if (gap <= 10) {
            gapDistribution.compute(10, (k, v) -> v + 1);
        } else if (gap <= 20) {
            gapDistribution.compute(20, (k, v) -> v + 1);
        } else if (gap <= 50) {
            gapDistribution.compute(50, (k, v) -> v + 1);
        } else if (gap <= 100) {
            gapDistribution.compute(100, (k, v) -> v + 1);
        } else if (gap <= 200) {
            gapDistribution.compute(200, (k, v) -> v + 1);
        } else if (gap <= 500) {
            gapDistribution.compute(500, (k, v) -> v + 1);
        } else if (gap <= 1000) {
            gapDistribution.compute(1000, (k, v) -> v + 1);
        } else {
            gapDistribution.compute(9999, (k, v) -> v + 1);
        }
    }

    @PluginMethod
    public void createSocket(PluginCall call) {
        try {
            currentPort = call.getInt("port", 14550);
            
            // Читаем настройки уведомления из конфига
            JSObject notificationConfig = call.getObject("notification", null);
            if (notificationConfig != null) {
                notificationTitle = notificationConfig.getString("title", DEFAULT_NOTIFICATION_TITLE);
                notificationText = notificationConfig.getString("text", DEFAULT_NOTIFICATION_TEXT);
                notificationIcon = notificationConfig.getString("icon", DEFAULT_ICON);
                notificationChannelId = notificationConfig.getString("channelId", DEFAULT_CHANNEL_ID);
                notificationChannelName = notificationConfig.getString("channelName", DEFAULT_CHANNEL_NAME);
                
                Log.i(TAG, String.format("📱 Настройки уведомления: title='%s', text='%s', icon='%s'", 
                    notificationTitle, notificationText, notificationIcon));
            }
            
            closeSocket();

            Log.i(TAG, "Creating UDP socket on port " + currentPort);
            udpSocket = new DatagramSocket(currentPort);
            udpSocket.setReuseAddress(true);
            udpSocket.setBroadcast(true);
            udpSocket.setSoTimeout(50);
            udpSocket.setReceiveBufferSize(1024 * 1024);
            udpSocket.setSendBufferSize(65536);

            isSocketCreated.set(true);

            JSObject result = new JSObject();
            result.put("success", true);
            result.put("port", currentPort);
            call.resolve(result);

        } catch (Exception e) {
            Log.e(TAG, "Failed to create socket", e);
            call.reject("Failed to create socket: " + e.getMessage(), e);
        }
    }
    
    @PluginMethod
    public void startReading(PluginCall call) {
        if (!isSocketCreated.get() || udpSocket == null) {
            call.reject("Socket not created");
            return;
        }

        if (isRunning.getAndSet(true)) {
            call.resolve();
            return;
        }

        try {
            // 1. Запускаем Foreground Service
            startForegroundService();

            // 2. Запускаем поток чтения
            readThread = new Thread(this::readingLoop, "UDP-Receiver");
            readThread.setPriority(Thread.MAX_PRIORITY);
            readThread.start();

            // 3. Сбрасываем статистику
            totalPacketsReceived.set(0);
            totalPacketsSentToJs.set(0);
            totalMavlinkPackets.set(0);
            frequencyStartTime = System.currentTimeMillis();
            lastPacketTime = 0;
            maxGapDetectedOverall = 0;
            minGapDetectedOverall = Long.MAX_VALUE;
            totalGapSum.set(0);
            gapCount.set(0);
            initGapDistribution();
            lastSecondStartTime = System.currentTimeMillis();
            packetsInCurrentSecond = 0;
            currentFrequency = 0.0;
            
            // Сброс счетчиков частоты
            for (AtomicLong counter : packetCounters) {
                counter.set(0);
            }
            currentCounterIndex = 0;

            call.resolve();
            Log.d(TAG, "UDP reading started");

        } catch (Exception e) {
            Log.e(TAG, "Error starting reading", e);
            isRunning.set(false);
            stopForegroundService();
            call.reject("Failed to start: " + e.getMessage(), e);
        }
    }

    /**
     * НОВЫЙ МЕТОД: Обновление уведомления во время работы сервиса
     */
    /**
 * НОВЫЙ МЕТОД: Обновление уведомления во время работы сервиса
 */
    @PluginMethod
    public void updateNotification(PluginCall call) {
        try {
            if (!isForegroundServiceRunning) {
                Log.w(TAG, "Сервис не запущен, нельзя обновить уведомление");
                call.reject("Service not running");
                return;
            }
            
            // Читаем настройки напрямую, без вложенного объекта "notification"
            String newTitle = call.getString("title");
            String newText = call.getString("text");
            String newIcon = call.getString("icon");
            
            // Проверяем, что есть хотя бы одно поле для обновления
            if (newTitle == null && newText == null && newIcon == null) {
                call.reject("At least one notification field (title, text, or icon) is required");
                return;
            }
            
            // Обновляем настройки уведомления
            boolean hasChanges = false;
            
            if (newTitle != null && !newTitle.equals(notificationTitle)) {
                notificationTitle = newTitle;
                hasChanges = true;
                Log.d(TAG, "📱 Обновлен заголовок уведомления: " + notificationTitle);
            }
            
            if (newText != null && !newText.equals(notificationText)) {
                notificationText = newText;
                hasChanges = true;
                Log.d(TAG, "📱 Обновлен текст уведомления: " + notificationText);
            }
            
            if (newIcon != null && !newIcon.equals(notificationIcon)) {
                notificationIcon = newIcon;
                hasChanges = true;
                Log.d(TAG, "📱 Обновлена иконка уведомления: " + notificationIcon);
            }
            
            if (!hasChanges) {
                Log.d(TAG, "📱 Нет изменений в уведомлении");
                call.resolve();
                return;
            }
            
            // Отправляем обновление в сервис
            Context context = getContext();
            if (context != null) {
                Intent updateIntent = new Intent(context, FastUdpService.class);
                updateIntent.setPackage(context.getPackageName());
                updateIntent.setAction("UPDATE_NOTIFICATION");
                
                // Передаем новые настройки уведомления в сервис
                updateIntent.putExtra("notificationTitle", notificationTitle);
                updateIntent.putExtra("notificationText", notificationText);
                updateIntent.putExtra("notificationIcon", notificationIcon);
                
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(updateIntent);
                } else {
                    context.startService(updateIntent);
                }
                
                Log.d(TAG, "📱 Отправлен запрос на обновление уведомления");
            }
            
            call.resolve();
            
        } catch (Exception e) {
            Log.e(TAG, "Error updating notification", e);
            call.reject("Failed to update notification: " + e.getMessage(), e);
        }
    }

    private void readingLoop() {
        Log.i(TAG, "🚀 UDP reading loop started");
        
        acquireLocks();

        // Берем один буфер из пула для многократного использования
        byte[] receiveBuffer = acquireBuffer();
        
        try {
            // Создаем переиспользуемый DatagramPacket
            DatagramPacket tempPacket = new DatagramPacket(receiveBuffer, receiveBuffer.length);
            
            // Оптимизация: предварительно созданные коллекции
            List<byte[]> batch = new ArrayList<>(MAX_BATCH_SIZE);
            
            // Время начала текущей секунды для расчета частоты
            long currentSecondStart = System.currentTimeMillis();
            long packetsThisSecond = 0;

            while (isRunning.get() && udpSocket != null) {
                try {
                    // Сбрасываем длину пакета перед каждым использованием
                    tempPacket.setLength(receiveBuffer.length);
                    udpSocket.receive(tempPacket);

                    long receiveTime = System.currentTimeMillis();
                    totalPacketsReceived.incrementAndGet();
                    
                    // СТАТИСТИКА ПАУЗ
                    if (lastPacketTime > 0) {
                        long gap = receiveTime - lastPacketTime;
                        
                        // Атомарное обновление статистики пауз
                        totalGapSum.addAndGet(gap);
                        gapCount.incrementAndGet();
                        
                        if (gap > maxGapDetectedOverall) {
                            maxGapDetectedOverall = gap;
                        }
                        
                        if (gap < minGapDetectedOverall) {
                            minGapDetectedOverall = gap;
                        }
                        
                        // Обновляем распределение пауз
                        updateGapDistribution(gap);
                        
                        // Логируем большие паузы
                        if (gap > 250) { // Увеличили порог для логирования
                            Log.w(TAG, String.format("⚠️ Большая пауза: %dms", gap));
                        }
                    }
                    lastPacketTime = receiveTime;

                    // Копируем данные в новый массив
                    int packetLength = tempPacket.getLength();
                    byte[] packetData = copyBuffer.get();
                    if (packetData.length < packetLength) {
                        packetData = new byte[packetLength];
                        copyBuffer.set(packetData);
                    }
                    System.arraycopy(receiveBuffer, 0, packetData, 0, packetLength);

                    // ФИЛЬТРУЕМ И ДОБАВЛЯЕМ В БАТЧ
                    if (packetLength >= 12 && packetData[0] == (byte) 0xFD) {
                        // Создаем копию данных для батча
                        byte[] packetCopy = new byte[packetLength];
                        System.arraycopy(packetData, 0, packetCopy, 0, packetLength);
                        
                        batch.add(packetCopy);
                        totalMavlinkPackets.incrementAndGet();
                        
                        // Отправляем каждый пакет сразу (MAX_BATCH_SIZE = 1)
                        if (!batch.isEmpty()) {
                            sendRawBytesToJs(batch);
                            batch.clear();
                        }
                    }

                    // Расчет текущей частоты
                    packetsThisSecond++;
                    long now = System.currentTimeMillis();
                    
                    if (now - currentSecondStart >= 1000) {
                        // Обновляем кольцевой буфер счетчиков
                        currentCounterIndex = (currentCounterIndex + 1) % packetCounters.length;
                        packetCounters[currentCounterIndex].set(packetsThisSecond);
                        
                        // Рассчитываем среднюю частоту за последние 5 секунд
                        long totalLast5Seconds = 0;
                        int count = Math.min(5, packetCounters.length);
                        for (int i = 0; i < count; i++) {
                            int idx = (currentCounterIndex - i + packetCounters.length) % packetCounters.length;
                            totalLast5Seconds += packetCounters[idx].get();
                        }
                        
                        currentFrequency = totalLast5Seconds / (double) count;
                        this.currentFrequency = currentFrequency;
                        this.lastSecondStartTime = currentSecondStart;
                        
                        // Логируем статистику каждую секунду
                        long currentGapCount = gapCount.get();
                        double avgGap = currentGapCount > 0 ? 
                            (double) totalGapSum.get() / currentGapCount : 0;
                        
                        // Расширенная статистика
                        Log.d(TAG, String.format(
                            "📊 Статистика: частота=%.1fHz, паузы: avg=%.0fms, min=%dms, max=%dms",
                            currentFrequency, avgGap, 
                            minGapDetectedOverall == Long.MAX_VALUE ? 0 : minGapDetectedOverall,
                            maxGapDetectedOverall
                        ));
                        
                        currentSecondStart = now;
                        packetsThisSecond = 0;
                    }

                } catch (SocketTimeoutException e) {
                    // Нормально, продолжаем
                    continue;
                } catch (Exception e) {
                    if (isRunning.get()) {
                        Log.e(TAG, "Error in reading loop", e);
                        if (!batch.isEmpty()) {
                            sendRawBytesToJs(batch);
                            batch.clear();
                        }
                    }
                    break;
                }
            }

            // Финальная отправка при выходе
            if (!batch.isEmpty()) {
                sendRawBytesToJs(batch);
            }

        } finally {
            // Возвращаем буфер в пул при завершении
            releaseBuffer(receiveBuffer);
            releaseLocks();
            Log.i(TAG, "UDP reading loop stopped");
        }
    }

    @PluginMethod
    public void getStats(PluginCall call) {
        JSObject stats = new JSObject();
        long packetsReceived = totalPacketsReceived.get();
        long packetsSent = totalPacketsSentToJs.get();

        stats.put("totalPacketsReceived", packetsReceived);
        stats.put("totalPacketsSentToJs", packetsSent);
        stats.put("totalMavlinkPackets", totalMavlinkPackets.get());
        stats.put("isRunning", isRunning.get());
        stats.put("socketOpen", udpSocket != null && !udpSocket.isClosed());
        stats.put("port", currentPort);

        // Расчет средней частоты
        long elapsedMs = System.currentTimeMillis() - frequencyStartTime;

        // Частота UDP пакетов
        double udpFrequency = 0.0;
        if (elapsedMs > 1000) {
            udpFrequency = packetsReceived / (elapsedMs / 1000.0);
        }
        stats.put("udpFrequencyHz", udpFrequency);
        
        // Частота MAVLink пакетов
        double mavlinkFrequency = 0.0;
        if (elapsedMs > 1000) {
            mavlinkFrequency = totalMavlinkPackets.get() / (elapsedMs / 1000.0);
        }
        stats.put("mavlinkFrequencyHz", mavlinkFrequency);
        
        // Текущая частота (сглаженная за последние 5 секунд)
        stats.put("currentFrequencyHz", currentFrequency);

        // СТАТИСТИКА ПАУЗ
        long currentGapCount = gapCount.get();
        double avgGap = currentGapCount > 0 ? 
            (double) totalGapSum.get() / currentGapCount : 0;
        stats.put("avgGapMs", avgGap);
        stats.put("maxGapMs", maxGapDetectedOverall);
        stats.put("minGapMs", minGapDetectedOverall == Long.MAX_VALUE ? 0 : minGapDetectedOverall);
        
        // Распределение пауз
        JSObject gapDistributionObj = new JSObject();
        for (Integer key : gapDistribution.keySet()) {
            gapDistributionObj.put(String.valueOf(key), gapDistribution.get(key));
        }
        stats.put("gapDistribution", gapDistributionObj);
        
        // Проценты по категориям
        if (currentGapCount > 0) {
            // Хорошие паузы (<50ms)
            long goodGaps = gapDistribution.get(10) + gapDistribution.get(20) + gapDistribution.get(50);
            double goodPercentage = (double) goodGaps / currentGapCount * 100;
            stats.put("goodGapsPercentage", goodPercentage);
            stats.put("goodGapsCount", goodGaps);
            
            // Средние паузы (50-200ms)
            long mediumGaps = gapDistribution.get(100) + gapDistribution.get(200);
            double mediumPercentage = (double) mediumGaps / currentGapCount * 100;
            stats.put("mediumGapsPercentage", mediumPercentage);
            stats.put("mediumGapsCount", mediumGaps);
            
            // Плохие паузы (>200ms)
            long badGaps = gapDistribution.get(500) + gapDistribution.get(1000) + gapDistribution.get(9999);
            double badPercentage = (double) badGaps / currentGapCount * 100;
            stats.put("badGapsPercentage", badPercentage);
            stats.put("badGapsCount", badGaps);
            
            // Идеальные паузы (166ms ± 20ms для 6Hz)
            long expectedGap = 166; // 1000ms / 6Hz
            long idealRangeStart = expectedGap - 20;
            long idealRangeEnd = expectedGap + 20;
            long idealGaps = 0;
            
            // Оцениваем идеальные паузы (поскольку у нас нет точного распределения)
            if (idealRangeStart <= 10) idealGaps += gapDistribution.get(10);
            if (idealRangeStart <= 20 && idealRangeEnd >= 20) idealGaps += gapDistribution.get(20);
            if (idealRangeStart <= 50 && idealRangeEnd >= 50) idealGaps += gapDistribution.get(50);
            if (idealRangeStart <= 100 && idealRangeEnd >= 100) idealGaps += gapDistribution.get(100);
            if (idealRangeStart <= 200 && idealRangeEnd >= 200) idealGaps += gapDistribution.get(200);
            
            double idealPercentage = (double) idealGaps / currentGapCount * 100;
            stats.put("idealGapsPercentage", idealPercentage);
            stats.put("idealGapsCount", idealGaps);
            
        } else {
            stats.put("goodGapsPercentage", 0);
            stats.put("goodGapsCount", 0);
            stats.put("mediumGapsPercentage", 0);
            stats.put("mediumGapsCount", 0);
            stats.put("badGapsPercentage", 0);
            stats.put("badGapsCount", 0);
            stats.put("idealGapsPercentage", 0);
            stats.put("idealGapsCount", 0);
        }

        // Статистика батчей
        stats.put("totalBatchesSent", totalBatchesSent.get());

        double batchFrequency = 0.0;
        if (elapsedMs > 1000 && totalBatchesSent.get() > 0) {
            batchFrequency = totalBatchesSent.get() / (elapsedMs / 1000.0);
        }
        stats.put("batchFrequencyHz", batchFrequency);

        stats.put("minBatchIntervalMs", minBatchInterval == Long.MAX_VALUE ? 0 : minBatchInterval);
        stats.put("maxBatchIntervalMs", maxBatchInterval);
        stats.put("lastBatchIntervalMs", lastBatchSentTime > 0 ?
            System.currentTimeMillis() - lastBatchSentTime : 0);

        // Для отладки
        try {
            Log.d(TAG, String.format(
                "📊 Stats: UDP=%.1fHz (текущая=%.1fHz), MAVLink=%.1fHz, " +
                "паузы: avg=%.0fms, идеальные=%.1f%%",
                udpFrequency, currentFrequency, mavlinkFrequency, 
                avgGap, stats.getDouble("idealGapsPercentage")
            ));
        } catch (JSONException e) {
            Log.d(TAG, String.format(
                "📊 Stats: UDP=%.1fHz (текущая=%.1fHz), MAVLink=%.1fHz, " +
                "паузы: avg=%.0fms",
                udpFrequency, currentFrequency, mavlinkFrequency, avgGap
            ));
        }

        call.resolve(stats);
    }

    private void sendRawBytesToJs(List<byte[]> batch) {
        if (batch.isEmpty()) return;

        // 1. Считаем общий размер
        int totalSize = 0;
        for (byte[] packet : batch) {
            totalSize += packet.length;
        }

        // 2. Объединяем байты
        byte[] allBytes = new byte[totalSize];
        int position = 0;

        for (byte[] packet : batch) {
            System.arraycopy(packet, 0, allBytes, position, packet.length);
            position += packet.length;
        }

        // 3. Base64 кодируем
        String encodedData = Base64.encodeToString(allBytes, Base64.NO_WRAP);

        totalPacketsSentToJs.addAndGet(batch.size());

        // 4. Отправляем
        JSObject rawData = new JSObject();
        rawData.put("raw", encodedData);

        // Логирование
        if (System.currentTimeMillis() - lastBatchLogTime >= 5000) {
            Log.d(TAG, String.format(
                "📤 Отправлено в JS: %d MAVLink пакетов, всего отправлено: %d",
                batch.size(), totalPacketsSentToJs.get()
            ));
            lastBatchLogTime = System.currentTimeMillis();
        }

        long now = System.currentTimeMillis();
        totalBatchesSent.incrementAndGet();

        if (lastBatchSentTime > 0) {
            long interval = now - lastBatchSentTime;
            minBatchInterval = Math.min(minBatchInterval, interval);
            maxBatchInterval = Math.max(maxBatchInterval, interval);
        }
        lastBatchSentTime = now;

        mainHandler.post(() -> {
            try {
                notifyListeners("mavlinkRaw", rawData);
            } catch (Exception e) {
                Log.e(TAG, "Error sending raw data", e);
            }
        });
    }

    @PluginMethod
    public void stopReading(PluginCall call) {
        isRunning.set(false);

        if (readThread != null) {
            readThread.interrupt();
        }

        call.resolve();
        Log.d(TAG, "Reading stopped");
    }

    @PluginMethod
    public void closeSocket(PluginCall call) {
        closeSocket();
        call.resolve();
    }

    private void closeSocket() {
        // 1. Останавливаем чтение
        isRunning.set(false);
        isSocketCreated.set(false);

        if (readThread != null) {
            readThread.interrupt();
            try {
                readThread.join(100);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            readThread = null;
        }

        // 2. Закрываем сокет
        if (udpSocket != null) {
            udpSocket.close();
            udpSocket = null;
        }
        
        // 3. Останавливаем сервис
        stopForegroundService();
        
        // 4. Освобождаем lock'и
        releaseLocks();
        
        // 5. Очищаем пул буферов
        bufferPool.clear();

        Log.d(TAG, "Socket and Service closed");
    }

    @Override
    public void handleOnDestroy() {
        super.handleOnDestroy();
        
        // При уничтожении плагина гарантированно останавливаем все
        try {
            if (isRunning.get()) {
                isRunning.set(false);
            }
            
            stopForegroundService();
            releaseLocks();
            
            if (udpSocket != null && !udpSocket.isClosed()) {
                udpSocket.close();
            }
            
            // Очищаем пул
            bufferPool.clear();
            
            Log.d(TAG, "Plugin destroyed, all resources released");
            
        } catch (Exception e) {
            Log.e(TAG, "Error during plugin destruction", e);
        }
    }

    private void initializeLocks() {
        try {
            // 1. WifiLock для предотвращения сна Wi-Fi
            WifiManager wifiManager = (WifiManager) getContext()
                    .getApplicationContext()
                    .getSystemService(Context.WIFI_SERVICE);

            if (wifiManager != null) {
                wifiLock = wifiManager.createWifiLock(
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF,
                    "FastUdp::WifiLock"
                );
                wifiLock.setReferenceCounted(true);
            }

            // 2. WakeLock для предотвращения сна CPU
            PowerManager powerManager = (PowerManager) getContext()
                    .getApplicationContext()
                    .getSystemService(Context.POWER_SERVICE);

            if (powerManager != null) {
                wakeLock = powerManager.newWakeLock(
                    PowerManager.PARTIAL_WAKE_LOCK |
                    PowerManager.ACQUIRE_CAUSES_WAKEUP |
                    PowerManager.ON_AFTER_RELEASE,
                    "FastUdp::WakeLock"
                );
                wakeLock.setReferenceCounted(true);
            }

        } catch (Exception e) {
            Log.e(TAG, "Error creating locks", e);
        }
    }

    private void acquireLocks() {
        if (wifiLock != null && !wifiLock.isHeld()) {
            wifiLock.acquire();
        }

        if (wakeLock != null && !wakeLock.isHeld()) {
            wakeLock.acquire();
        }
    }

    private void releaseLocks() {
        if (wakeLock != null && wakeLock.isHeld()) {
            wakeLock.release();
        }

        if (wifiLock != null && wifiLock.isHeld()) {
            wifiLock.release();
        }
    }
    
    private void startForegroundService() {
        synchronized (FastUdpPlugin.class) {
            try {
                if (isForegroundServiceRunning) {
                    return;
                }
                
                Context context = getContext();
                if (context == null) {
                    Log.e(TAG, "Context is null, cannot start service");
                    return;
                }
                
                Intent serviceIntent = new Intent(context, FastUdpService.class);
                serviceIntent.setPackage(context.getPackageName());
                
                // Передаем настройки уведомления в сервис
                serviceIntent.putExtra("notificationTitle", notificationTitle);
                serviceIntent.putExtra("notificationText", notificationText);
                serviceIntent.putExtra("notificationIcon", notificationIcon);
                serviceIntent.putExtra("channelId", notificationChannelId);
                serviceIntent.putExtra("channelName", notificationChannelName);
                
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(serviceIntent);
                } else {
                    context.startService(serviceIntent);
                }
                
                isForegroundServiceRunning = true;
                
            } catch (SecurityException e) {
                Log.e(TAG, "SecurityException", e);
                isForegroundServiceRunning = false;
            } catch (Exception e) {
                Log.e(TAG, "Ошибка при запуске сервиса", e);
                isForegroundServiceRunning = false;
            }
        }
    }

    private void stopForegroundService() {
        synchronized (FastUdpPlugin.class) {
            try {
                if (!isForegroundServiceRunning) {
                    return;
                }
                
                Context context = getContext();
                if (context != null) {
                    Intent serviceIntent = new Intent(context, FastUdpService.class);
                    serviceIntent.setPackage(context.getPackageName());
                    context.stopService(serviceIntent);
                }
            } catch (Exception e) {
                Log.e(TAG, "Ошибка при остановке сервиса", e);
            } finally {
                isForegroundServiceRunning = false;
            }
        }
    }
}
