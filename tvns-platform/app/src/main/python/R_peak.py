import pandas as pd
# import matplotlib.pyplot as plt
import numpy as np
import math
from scipy import fftpack
from scipy import signal

def R_peak(dataset, fs):
    red_peak_ind, _ = signal.find_peaks(dataset, distance=fs * 0.5)
    ybeat = [dataset[x] for x in red_peak_ind]  # 得到所有峰值的y值（画图用）
    # print(peaklist)
    # print(type(peaklist))
    return red_peak_ind


def ppg_coherence(ppgsignal, sampling_rate):
    # ppgsignal -= np.mean(ppgsignal)
    peaks, _ = signal.find_peaks(ppgsignal, distance=100)  # 根据实际情况设置峰值检测的参数
    rr_intervals = np.diff(peaks)  # 计算相邻心搏峰之间的时间间隔
    # 假设rr_intervals中存在缺失值或不完整的数据点
    # 这里使用线性插值方法进行填补
    if np.isnan(rr_intervals).any():
        missing_indices = np.where(np.isnan(rr_intervals))[0]
        non_missing_indices = np.where(~np.isnan(rr_intervals))[0]
        rr_intervals_interp = np.interp(missing_indices, non_missing_indices,
                                        rr_intervals[~np.isnan(rr_intervals)])
        rr_intervals[missing_indices] = rr_intervals_interp

    # 假设RR间隔超过阈值的值被认为是异常值，将其设置为平均值
    threshold = 2.5  # 阈值，根据实际情况设定
    rr_intervals_processed = np.where(rr_intervals > threshold * np.mean(rr_intervals),
                                      np.mean(rr_intervals),
                                      rr_intervals)  # 使用移动平均方法进行平滑
    window_size = 5  # 窗口大小，根据实际情况设定
    rr_intervals_smoothed = np.convolve(rr_intervals_processed, np.ones(window_size) / window_size,
                                        mode='same')

    # 4. 标准化
    rr_intervals_normalized = (rr_intervals_smoothed - np.mean(rr_intervals_smoothed)) / np.std(
        rr_intervals_smoothed)
    time = len(ppgsignal) / sampling_rate
    sampling_rate1 = len(rr_intervals_normalized) / time
    # 5. 计算功率谱密度
    frequencies, power_spectrum = signal.welch(rr_intervals_normalized, fs=sampling_rate1)
    # plt.plot(frequencies, power_spectrum)
    # plt.show(block=True)
    # 频率向量
    # freqs = np.arange(int(n/2))*(sampling_rate/n)
    # 需要进行插值的频率范围
    # f_interp = np.linspace(0.04, 0.26, num=20)  # 需要插值的频率范围
    #
    # 需要进行插值的频率范围
    f_interp = np.linspace(0.04, 0.26, num=20)  # 需要插值的频率范围
    #
    # # 使用线性插值进行插值
    P_interp = np.interp(f_interp, frequencies, power_spectrum)
    total_power = np.trapz(power_spectrum[(frequencies >= 0.0033) & (frequencies <= 0.4)],
                           frequencies[(frequencies >= 0.0033) & (frequencies <= 0.4)])
    mask = (f_interp >= 0.04) & (f_interp <= 0.26)  # 构造掩码，仅保留0.04-0.26Hz范围内的数据
    f_masked = f_interp[mask]
    Pxx_masked = P_interp[mask]
    max_index = np.abs(f_interp - 0.1).argmin()  # 获取最大值的索引
    max_freq = f_masked[max_index]  # 获取最大值所在的频率
    # print(f"最大值为 {Pxx_masked[max_index]}，对应的频率为 {max_freq} Hz")

    # 计算coherence
    A_masked = np.trapz(Pxx_masked[(f_masked >= max_freq - 0.015) & (f_masked <= max_freq + 0.015)],
                        f_masked[(f_masked >= max_freq - 0.015) & (
                                    f_masked <= max_freq + 0.015)])  # 计算0.03Hz范围内的积分A
    coherence = (A_masked / (total_power - A_masked))
    # print(f"coherence 为 {coherence}")
    return coherence


def Spectrue_evaluation(ppgsignal, fs):
    peaks, _ = signal.find_peaks(ppgsignal, distance=100)  # 根据实际情况设置峰值检测的参数
    rr_intervals = np.diff(peaks)  # 计算相邻心搏峰之间的时间间隔
    # 假设rr_intervals中存在缺失值或不完整的数据点
    # 这里使用线性插值方法进行填补
    if np.isnan(rr_intervals).any():
        missing_indices = np.where(np.isnan(rr_intervals))[0]
        non_missing_indices = np.where(~np.isnan(rr_intervals))[0]
        rr_intervals_interp = np.interp(missing_indices, non_missing_indices,
                                        rr_intervals[~np.isnan(rr_intervals)])
        rr_intervals[missing_indices] = rr_intervals_interp

    # 假设RR间隔超过阈值的值被认为是异常值，将其设置为平均值
    threshold = 2.5  # 阈值，根据实际情况设定
    rr_intervals_processed = np.where(rr_intervals > threshold * np.mean(rr_intervals),
                                      np.mean(rr_intervals),
                                      rr_intervals)  # 使用移动平均方法进行平滑
    window_size = 5  # 窗口大小，根据实际情况设定
    rr_intervals_smoothed = np.convolve(rr_intervals_processed, np.ones(window_size) / window_size,
                                        mode='same')

    # 4. 标准化
    rr_intervals_normalized = (rr_intervals_smoothed - np.mean(rr_intervals_smoothed)) / np.std(
        rr_intervals_smoothed)
    time = len(ppgsignal) / fs
    fs = len(rr_intervals_normalized) / time
    # 5. 计算功率谱密度
    frequencies, power_spectrum = signal.welch(rr_intervals_normalized, fs=fs)
    # plt.plot(frequencies, power_spectrum)
    # plt.show(block=True)
    return power_spectrum

# if __name__ == '__main__':
#     dataset = pd.read_csv("D:\耳部PPG数据\数据\滤波后PPG数据.csv")  # 读取数据
#     peaklist,ybeat = R_peak(dataset, 0.75, 200)  # 调用该函数
#     plt.title("Detected peaks in signal")
#     plt.xlim(0, 2500)
#     plt.plot(dataset, alpha=0.5, color='blue')  # Plot semi-transparent HR
#     plt.scatter(peaklist, ybeat, color='red')  # 画出检测的峰值
#     plt.show()
