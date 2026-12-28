package io.rustics.gram;

import java.math.BigDecimal;
import java.text.DateFormat;
import java.text.NumberFormat;
import java.util.Currency;
import java.util.Date;
import java.util.Locale;

final class WalletFormat {
    private WalletFormat(){}
    static String price(String code,long amount,Locale locale){
        if(code==null || !code.matches("[A-Z]{3}") || code.equals("XXX") || code.equals("XTS") || amount<0)return null;
        try{
            int scale=Currency.getInstance(code).getDefaultFractionDigits();
            if(scale<0 || scale>9)return null;
            NumberFormat number=NumberFormat.getNumberInstance(locale);
            number.setMinimumFractionDigits(scale);
            number.setMaximumFractionDigits(scale);
            return code+" "+number.format(BigDecimal.valueOf(amount,scale));
        }catch(IllegalArgumentException ex){return null;}
    }
    static String stars(long amount,int nanos,Locale locale){
        BigDecimal value=BigDecimal.valueOf(amount).add(BigDecimal.valueOf(nanos,9));
        NumberFormat number=NumberFormat.getNumberInstance(locale);
        number.setMinimumFractionDigits(0);
        number.setMaximumFractionDigits(9);
        return number.format(value);
    }
    static String date(long seconds,Locale locale){
        if(seconds<=0 || seconds>Long.MAX_VALUE/1000)return Texts.get(R.string.wallet_unknown_date);
        return DateFormat.getDateTimeInstance(DateFormat.MEDIUM,DateFormat.SHORT,locale)
                .format(new Date(seconds*1000));
    }
    static String period(int seconds){
        if(seconds<=0)return Texts.get(R.string.wallet_unknown_date);
        int[] units={86400,3600,60,1};
        int[] labels={R.string.wallet_days,R.string.wallet_hours,R.string.wallet_minutes,R.string.wallet_seconds};
        StringBuilder text=new StringBuilder();
        for(int i=0;i<units.length;i++){
            int count=seconds/units[i];
            seconds%=units[i];
            if(count>0){
                if(text.length()>0)text.append(" ");
                text.append(String.format(Texts.locale(),Texts.get(labels[i]),count));
            }
        }
        return text.toString();
    }
}
