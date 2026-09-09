package com.example.platform;

import org.junit.Test;

import static org.junit.Assert.*;

import com.example.platform.ecg.EcgProcessor;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;


/**
 * Example local unit test, which will execute on the development machine (host).
 *
 * @see <a href="http://d.android.com/tools/testing">Testing documentation</a>
 */
public class ExampleUnitTest {
    public String bytesToHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) {
            sb.append(String.format("%02X ", b & 0xFF));
        }
        return sb.toString().trim();
    }


    @Test
    public void addition_isCorrect() {
        assertEquals(4, 2 + 2);
        int[] arr1 = new int[10];
        Arrays.fill(arr1,1);
        int[] arr2 = new int[20];
        System.arraycopy(arr1,0,arr2,10,10);
        System.out.println(Arrays.toString(arr2));
    }

    @Test
    public void realTimeProcess() {
        int times = 100;
        List<Integer> deviations = new ArrayList<>();
        Random random = new Random();
        do{
            int targetHR = 60;
            double[] testData = EcgProcessor.INSTANCE.generateSyntheticEcgData(targetHR,60);
            System.out.println(targetHR + " === " + EcgProcessor.INSTANCE.calculateHeartRate(testData));
            //eviations.add(Math.abs(targetHR - EcgProcessor.INSTANCE.calculateHeartRate(testData)));
        }
        while (times -- > 0);
        System.out.println(deviations);
    }

    @Test
    public void timeTest() {
        int targetHR = 60;
        int warmupIterations = 100;    // 预热次数，让 JVM 触发 JIT 编译
        int testIterations = 1000;     // 实际测算的循环次数

        // 1. 预热阶段（不计入时间）
        for (int i = 0; i < warmupIterations; i++) {
            double[] testData = EcgProcessor.INSTANCE.generateSyntheticEcgData(targetHR, 300);
            EcgProcessor.INSTANCE.calculateRMSSD(testData);
        }

        // 2. 测算阶段
        long startTime = System.nanoTime(); // 使用纳秒级高精度时钟

        for (int i = 0; i < testIterations; i++) {
            double[] testData = EcgProcessor.INSTANCE.generateSyntheticEcgData(targetHR, 300);
            EcgProcessor.INSTANCE.calculateRMSSD(testData);
        }

        long endTime = System.nanoTime();

        // 3. 计算并输出结果
        long totalTimeNanos = endTime - startTime;
        // 将纳秒(ns)转换为毫秒(ms)，并除以循环次数求平均
        double averageTimeMs = (double) totalTimeNanos / 1_000_000.0 / testIterations;

        System.out.printf("循环 %d 次，总耗时: %.2f ms\n", testIterations, totalTimeNanos / 1_000_000.0);
        System.out.printf("单次平均执行耗时: %.5f ms\n", averageTimeMs);

        // 为了验证逻辑正确性，最后单独输出一次结果
        double[] finalData = EcgProcessor.INSTANCE.generateSyntheticEcgData(targetHR, 60);
        System.out.println("正确性校验: " + targetHR + " === " + EcgProcessor.INSTANCE.calculateHeartRate(finalData));
    }


    @Test
    public void rmssd(){
        int times = 3;
        List<Double> res = new ArrayList<>();
        Random random = new Random();
        do{
            int targetHR = 72;
            double[] testData = EcgProcessor.INSTANCE.generateSyntheticEcgData(targetHR,20 * 60);
            res.add(EcgProcessor.INSTANCE.calculateRMSSD(testData));
        }
        while (times -- > 0);
        System.out.println(res);
    }

    @Test
    public void frequencyDomain() {
        int times = 10;
        List<Double> ratio = new ArrayList<>();
        List<Double> lf = new ArrayList<>();
        List<Double> hf = new ArrayList<>();

        Random random = new Random();
        do{
            int targetHR = 75;
            double[] testData = EcgProcessor.INSTANCE.generateSyntheticEcgData(targetHR,180);
            // System.out.println(targetHR + " === " + EcgProcessor.INSTANCE.calculateHeartRate(testData));
            EcgProcessor.HrvFrequencyMetrics res = EcgProcessor.INSTANCE.calculateHrvFrequencyMetrics(testData);
            lf.add(res.getLf());
            hf.add(res.getHf());
            ratio.add(res.getLfHfRatio());
        }
        while (times -- > 0);
        System.out.println(lf);
        System.out.println(hf);
        System.out.println(ratio);
    }

    @Test
    public void coherence() {
        int times = 10;
        List<Double> res = new ArrayList<>();
        Random random = new Random();
        do{
            int targetHR = 70 + random.nextInt(10);
            double[] testData = EcgProcessor.INSTANCE.generateSyntheticEcgData(targetHR,150);
            // System.out.println(targetHR + " === " + EcgProcessor.INSTANCE.calculateHeartRate(testData));
            res.add(EcgProcessor.INSTANCE.calculateCoherence(testData));
        }
        while (times -- > 0);
        System.out.println(res);
    }
}