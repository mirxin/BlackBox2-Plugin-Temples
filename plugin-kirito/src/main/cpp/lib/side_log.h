#pragma once

#include <atomic>
#include <thread>
#include <vector>
#include <string>
#include <mutex>
#include <condition_variable>
#include <android/log.h>
#include <chrono>

#define SIDE_LOG_TAG "InjectDemoS"

class SideLog {
public:
    struct LogEntry {
        std::string message;
        std::chrono::steady_clock::time_point timestamp;
    };

    static SideLog& GetInstance() {
        static SideLog instance;
        return instance;
    }

    // 非阻塞的日志添加
    void AddLog(const char* format, ...) {
        if (!is_running_.load(std::memory_order_acquire)) {
            return;
        }

        char buffer[512];
        va_list args;
        va_start(args, format);
        vsnprintf(buffer, sizeof(buffer), format, args);
        va_end(args);

        std::lock_guard<std::mutex> lock(mutex_);
        
        // 如果缓冲区满了，丢弃最早的日志
        if (logs_.size() >= MAX_BUFFER_SIZE) {
            logs_.erase(logs_.begin());
        }
        
        logs_.emplace_back(LogEntry{std::string(buffer), std::chrono::steady_clock::now()});
        cv_.notify_one();
    }

    // 启动后台线程
    void Start() {
        if (is_running_.exchange(true, std::memory_order_acq_rel)) {
            return; // 已经启动
        }
        
        worker_thread_ = std::thread([this]() {
            __android_log_write(ANDROID_LOG_INFO, SIDE_LOG_TAG, "SideLog thread started");
            
            while (is_running_.load(std::memory_order_acquire)) {
                std::unique_lock<std::mutex> lock(mutex_);
                
                // 等待有日志或者超时
                cv_.wait_for(lock, std::chrono::milliseconds(100), [this]() {
                    return !logs_.empty() || !is_running_.load(std::memory_order_acquire);
                });
                
                // 处理所有待打印的日志
                while (!logs_.empty()) {
                    auto entry = std::move(logs_.front());
                    logs_.erase(logs_.begin());
                    lock.unlock();
                    
                    // 在这里安全地打印日志
                    __android_log_print(ANDROID_LOG_INFO, SIDE_LOG_TAG, "%s", entry.message.c_str());
                    
                    lock.lock();
                }
            }
            
            __android_log_write(ANDROID_LOG_INFO, SIDE_LOG_TAG, "SideLog thread stopped");
        });
    }

    // 停止后台线程
    void Stop() {
        if (!is_running_.load(std::memory_order_acquire)) {
            return;
        }
        
        is_running_.store(false, std::memory_order_release);
        cv_.notify_all();
        
        if (worker_thread_.joinable()) {
            worker_thread_.join();
        }
    }

    // 获取当前缓冲区大小（用于调试）
    size_t GetBufferSize() {
        std::lock_guard<std::mutex> lock(mutex_);
        return logs_.size();
    }

private:
    SideLog() = default;
    ~SideLog() { Stop(); }
    
    SideLog(const SideLog&) = delete;
    SideLog& operator=(const SideLog&) = delete;

    static constexpr size_t MAX_BUFFER_SIZE = 1000;
    
    std::vector<LogEntry> logs_;
    std::mutex mutex_;
    std::condition_variable cv_;
    std::thread worker_thread_;
    std::atomic<bool> is_running_{false};
};

// 便捷宏，保持和LOGI类似的用法
#define SIDE_LOGI(...) SideLog::GetInstance().AddLog(__VA_ARGS__)