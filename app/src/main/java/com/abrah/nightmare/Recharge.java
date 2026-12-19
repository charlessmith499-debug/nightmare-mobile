package com.abrah.nightmare;

/** Missing readings never release a charge hold. Charging alone is insufficient. */
public final class Recharge {
    public static boolean held(boolean before, boolean enabled, int percent, int low, int high){
        if(low<1 || high>100 || low>=high)throw new IllegalArgumentException("Invalid battery thresholds");
        if(!enabled)return false;
        if(percent<0 || percent>100)return before;
        return before ? percent<high : percent<=low;
    }
    public static boolean blocked(boolean charge,boolean thermal,boolean manual){
        return charge || thermal || manual;
    }
}
