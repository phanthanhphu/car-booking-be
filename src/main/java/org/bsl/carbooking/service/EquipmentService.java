package org.bsl.carbooking.service;

import org.bsl.carbooking.common.socket.AppSocketPublisher;
import org.bsl.carbooking.dto.Dtos.*;
import org.bsl.carbooking.exception.AppException;
import org.bsl.carbooking.model.*;
import org.bsl.carbooking.repository.*;
import org.springframework.stereotype.Service;
import java.util.*;

@Service
public class EquipmentService {
    private static final Set<String> CATEGORIES=Set.of("DISPLAY","VIDEO","AUDIO","PRESENTATION","CONNECTIVITY","OTHER");
    private final EquipmentRepository equipment;
    private final MeetingRoomRepository rooms;
    private final AppSocketPublisher socket;

    public EquipmentService(EquipmentRepository equipment,MeetingRoomRepository rooms,AppSocketPublisher socket){
        this.equipment=equipment;this.rooms=rooms;this.socket=socket;
    }
    public static EquipmentResponse response(Equipment e){
        return new EquipmentResponse(e.getId(),e.getCode(),e.getName(),e.getCategory(),e.getDescription(),e.getStatus());
    }
    public List<EquipmentResponse> list(){return equipment.findAllByOrderByNameAsc().stream().map(EquipmentService::response).toList();}
    public EquipmentResponse get(String id){return response(find(id));}
    private Equipment find(String id){return equipment.findById(id).orElseThrow(()->AppException.notFound("Equipment not found."));}

    public EquipmentResponse create(EquipmentRequest req){
        String code=req.code().trim().toUpperCase(Locale.ROOT);
        if(equipment.existsByCodeIgnoreCase(code))throw AppException.conflict("EQUIPMENT_CODE_EXISTS","This equipment code already exists.");
        Equipment item=new Equipment();apply(item,req);EquipmentResponse saved=response(equipment.save(item));
        socket.publish("EQUIPMENT_CHANGED");return saved;
    }
    public EquipmentResponse update(String id,EquipmentRequest req){
        Equipment item=find(id);
        String code=req.code().trim();
        if(!item.getCode().equalsIgnoreCase(code)&&equipment.existsByCodeIgnoreCase(code))
            throw AppException.conflict("EQUIPMENT_CODE_EXISTS","This equipment code already exists.");
        if(req.status()==EquipmentStatus.INACTIVE && item.getStatus()!=EquipmentStatus.INACTIVE && isAssigned(id))
            throw AppException.conflict("EQUIPMENT_IN_USE","This equipment is assigned to a meeting room. Remove it from the room before deactivating it.");
        apply(item,req);EquipmentResponse saved=response(equipment.save(item));
        socket.publish("EQUIPMENT_CHANGED");socket.publish("ROOM_CHANGED");return saved;
    }
    public void delete(String id){
        Equipment item=find(id);
        if(isAssigned(id))throw AppException.conflict("EQUIPMENT_IN_USE","This equipment is assigned to a meeting room. Remove it from the room before deleting it.");
        equipment.delete(item);socket.publish("EQUIPMENT_CHANGED");
    }
    private boolean isAssigned(String id){return rooms.existsByEquipmentIdsContaining(id);}
    private void apply(Equipment item,EquipmentRequest req){
        String category=req.category().trim().toUpperCase(Locale.ROOT);
        if(!CATEGORIES.contains(category))throw AppException.badRequest("INVALID_EQUIPMENT_CATEGORY","Invalid equipment category.");
        item.setCode(req.code().trim().toUpperCase(Locale.ROOT));
        item.setName(req.name().trim());item.setCategory(category);
        item.setDescription(req.description()==null?"":req.description().trim());item.setStatus(req.status());
    }
}
