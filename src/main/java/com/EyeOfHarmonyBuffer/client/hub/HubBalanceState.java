package com.EyeOfHarmonyBuffer.client.hub;

import java.math.BigInteger;

/**
 * Hub 顶部两个货币的余额缓存（服务端每秒推一次）。
 *
 * <p>显示用<b>科学计数法</b>：{@code 1e0}、{@code 3e5} —— 尾数四舍五入成一位整数，
 * 进位到 10 时指数 +1（{@code 9.6e5 → 1e6}）。
 */
public final class HubBalanceState {

    private static volatile String euRaw = "0";
    private static volatile String ouRaw = "0";

    /**
     * 换算结果的缓存。
     *
     * <p>{@link #sci(String)} 要走 BigInteger 解析 + 十进制展开 + 至少十次大数运算，
     * 而 {@code euText()/ouText()} 是<b>每帧</b>被顶栏取用的；真正的数值一秒才变一次。
     * 这里只对"输入字符串没变"的情况直接返回上次的结果。
     */
    private static String euCacheRaw;
    private static String euCacheText = "0e0";
    private static String ouCacheRaw;
    private static String ouCacheText = "0e0";

    private HubBalanceState() {}

    public static void apply(String eu, String ou) {
        if (eu != null) {
            euRaw = eu;
        }
        if (ou != null) {
            ouRaw = ou;
        }
    }

    /** 无线 EU 储量（科学计数法）。 */
    public static String euText() {
        String raw = euRaw;
        if (!raw.equals(euCacheRaw)) {
            euCacheRaw = raw;
            euCacheText = sci(raw);
        }
        return euCacheText;
    }

    /** 源石能量（科学计数法）。 */
    public static String ouText() {
        String raw = ouRaw;
        if (!raw.equals(ouCacheRaw)) {
            ouCacheRaw = raw;
            ouCacheText = sci(raw);
        }
        return ouCacheText;
    }

    /** 十进制字符串 → 科学计数法字符串。 */
    public static String sci(String raw) {
        BigInteger v;
        try {
            v = new BigInteger(raw);
        } catch (Exception e) {
            return "0e0";
        }
        if (v.signum() == 0) {
            return "0e0";
        }
        boolean negative = v.signum() < 0;
        BigInteger abs = v.abs();
        int exp = abs.toString().length() - 1;
        BigInteger ten = BigInteger.TEN.pow(exp);
        BigInteger mant = abs.divide(ten);
        // 四舍五入：余数的两倍 >= 除数就进位
        if (abs.subtract(mant.multiply(ten))
            .shiftLeft(1)
            .compareTo(ten) >= 0) {
            mant = mant.add(BigInteger.ONE);
        }
        if (mant.compareTo(BigInteger.TEN) >= 0) {
            mant = BigInteger.ONE;
            exp++;
        }
        return (negative ? "-" : "") + mant + "e" + exp;
    }
}
