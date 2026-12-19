import com.abrah.nightmare.Recharge;
public class RechargeTest {
    public static void main(String[] args){
        for(int i=0;i<100;i++){
            int low=1+i%50,high=100-i%50;
            boolean hold=false;
            for(int percent=100;percent>=0;percent--){
                hold=Recharge.held(hold,true,percent,low,high);
                if(hold!=(percent<=low))throw new AssertionError("discharge");
            }
            for(int percent=-1;percent<=100;percent++){
                hold=Recharge.held(hold,true,percent,low,high);
                if(hold!=(percent<high))throw new AssertionError("recharge");
            }
        }
        boolean held=false;
        for(int cycle=0;cycle<3;cycle++){
            held=Recharge.held(held,true,10,10,100);
            if(!held||!Recharge.held(held,true,99,10,100))throw new AssertionError();
            held=Recharge.held(held,true,100,10,100);
            if(held)throw new AssertionError();
        }
        for(int flags=0;flags<8;flags++){
            if(Recharge.blocked((flags&1)!=0,(flags&2)!=0,(flags&4)!=0)!=(flags!=0))throw new AssertionError();
        }
        if(Recharge.held(true,false,1,10,100))throw new AssertionError();
        System.out.println("100 threshold pairs, 3 full cycles, unknown charge, opt-out and 8 pause combinations passed");
    }
}
