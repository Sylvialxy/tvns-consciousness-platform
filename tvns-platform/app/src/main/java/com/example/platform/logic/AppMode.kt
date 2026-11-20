package com.example.platform.logic;

enum class AppMode {
    BASE,       // 基线采集
    HRVB,       // 呼吸训练
    tVNS,       // 刺激干预
    EXPERIMENT, // tVNS实验
    HEART_RATE_TRIGGER, // 心率越阈触发联调
    IDLE        // 空闲状态
}
