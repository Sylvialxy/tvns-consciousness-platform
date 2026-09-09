import pandas as pd
# import matplotlib.pyplot as plt
import numpy as np
import math


def R_peak(dataset, hrw, fs):

    # 转ndarray
    dataset = np.array([dataset])
    # 转DataFrame
    dataset = pd.DataFrame(dataset)
    # 转置一下
    dataset = pd.DataFrame(dataset.values.T)

    mov_avg = dataset.rolling(int(hrw * fs)).mean()  # 计算滑动平均,hrw表示窗口大小

    # 在左右0.75s内返回NaN时, 用信号的平均值代替
    avg_hr = (np.mean(dataset))  # 计算信号的平均值
    avg_hr = avg_hr.values
    mov_avg = mov_avg.values
    mov_avg = [avg_hr if math.isnan(x) else x for x in mov_avg]  # 若该点处值为NaN，则用信号平均值代替

    # 标注感兴趣的区域
    window = []
    peaklist = []
    listpos = 0  # 使用listpos这个变量在不同的列上移动
    dataset = dataset.values

    for datapoint in dataset:
        rollingmean = mov_avg[listpos]  # 得到局部均值

        if (datapoint <= rollingmean) and (len(window) < 1):  # 这时若检测不到 R -> 什么都不用做
            listpos += 1
        elif (datapoint > rollingmean):  # 如果信号高于平均值, 标注为 ROI
            window.append(datapoint)
            listpos += 1
        else:  # 如果信号低于局部均值->确定最高点
            beatposition = listpos - len(window) + (window.index(max(window)))  # 标注这个点的位置
            peaklist.append(beatposition)  # 检测到峰值
            window = []  # 清空标注的ROI
            listpos += 1
    ybeat = [dataset[x] for x in peaklist]  # 得到所有峰值的y值（画图用）
    # print(peaklist)
    # print(type(peaklist))
    return peaklist

def cal_deriv(x, y):  # x, y的类型均为list

    diff_x = []  # 用来存储x列表中的两数之差
    for i, j in zip(x[0::], x[1::]):
        diff_x.append(j - i)

    diff_y = []  # 用来存储y列表中的两数之差
    for i, j in zip(y[0::], y[1::]):
        diff_y.append(j - i)

    slopes = []  # 用来存储斜率
    for i in range(len(diff_y)):
        slopes.append(diff_y[i] / diff_x[i])

    deriv = []  # 用来存储一阶导数
    for i, j in zip(slopes[0::], slopes[1::]):
        deriv.append((0.5 * (i + j)))  # 根据离散点导数的定义，计算并存储结果
    deriv.insert(0, slopes[0])  # (左)端点的导数即为与其最近点的斜率
    deriv.append(slopes[-1])  # (右)端点的导数即为与其最近点的斜率
    return deriv  # 返回存储一阶导数结果的列表
