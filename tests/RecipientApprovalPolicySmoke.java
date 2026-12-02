import org.bsl.carbooking.car.RecipientApprovalPolicy;
import java.util.*;
public class RecipientApprovalPolicySmoke {
    static int count;
    static void check(boolean expected, String email, Collection<String> enabled) {
        if (RecipientApprovalPolicy.isExempt(email, enabled) != expected) throw new AssertionError("Unexpected exemption for " + email);
        count++;
    }
    public static void main(String[] args) {
        check(true,"manager@example.com",List.of("manager@example.com"));
        check(true," MANAGER@EXAMPLE.COM ",List.of(" manager@example.com "));
        check(true,"b@example.com",List.of("a@example.com","b@example.com"));
        check(false,"manager@example.com",List.of());
        check(false,"other@example.com",List.of("manager@example.com"));
        check(false,"manager@example.com.evil",List.of("manager@example.com"));
        check(false,"manager",List.of("manager@example.com"));
        check(false,null,List.of("manager@example.com"));
        check(false," ",List.of(" "));
        check(false,"manager@example.com",null);
        check(false,"manager@example.com",Arrays.asList(null,"other@example.com"));
        System.out.println(count+" recipient exemption assertions passed");
    }
}
