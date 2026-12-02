import org.bsl.carbooking.model.Role;
public class CarManagerRoleSmoke {
  public static void main(String[] args) {
    int checks=0;
    for(Role role:Role.values()) {
      boolean fleet=role==Role.ADMIN||role==Role.CAR_MANAGER;
      if(role.canManageCars()!=fleet)throw new AssertionError(role+" fleet permission"); checks++;
      if(role.canReviewCarRequests()!=(fleet||role==Role.ROOM_MANAGER))throw new AssertionError(role+" car approvals"); checks++;
      if(role.canManageUsers()!=(role==Role.ADMIN))throw new AssertionError(role+" users permission"); checks++;
      if(role.canManageRooms()!=(role==Role.ADMIN||role==Role.ROOM_MANAGER))throw new AssertionError(role+" legacy room permission"); checks++;
    }
    if(Role.valueOf("CAR_MANAGER")!=Role.CAR_MANAGER)throw new AssertionError("enum persistence"); checks++;
    System.out.println(checks+" role checks passed");
  }
}
