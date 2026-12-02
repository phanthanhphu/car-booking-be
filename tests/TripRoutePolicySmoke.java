import java.util.List;
import org.bsl.carbooking.car.TripRoutePolicy;
import org.bsl.carbooking.car.TripRoutePolicy.Route;
class TripRoutePolicySmoke {
 static int n=0;
 static void check(boolean actual,boolean expected){if(actual!=expected)throw new AssertionError("Case "+(n+1));n++;}
 public static void main(String[] args){
  var a=new Route("p","Office","d","Factory A");
  check(TripRoutePolicy.sameRoute(a,a),true);
  check(TripRoutePolicy.sameRoute(a,new Route("p","Office","d","Factory B")),false);
  check(TripRoutePolicy.sameRoute(a,new Route("p","Factory B","d","Factory A")),false);
  check(TripRoutePolicy.sameRoute(a,new Route("d","Factory A","p","Office")),false);
  check(TripRoutePolicy.sameRoute(a,new Route("p","Office","x","Factory A")),false);
  var legacy=new Route(null," office ",null," FACTORY A ");
  check(TripRoutePolicy.sameRoute(a,legacy),true);
  check(TripRoutePolicy.sameRoute(a,new Route("p","Office","d","")),false);
  check(TripRoutePolicy.allSame(List.of(legacy,a,new Route("p","Office","x","Factory A"))),false);
  check(TripRoutePolicy.allSame(List.of(a,legacy)),true);
  check(TripRoutePolicy.allSame(List.of(a)),true);
  System.out.println(n+" route policy checks passed");
 }
}
