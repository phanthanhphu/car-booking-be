package org.bsl.carbooking.car;
import java.util.List;
import org.springframework.data.mongodb.repository.MongoRepository;

public interface JoinProposalRepository extends MongoRepository<JoinProposal,String> {
    List<JoinProposal> findByState(String state);
    List<JoinProposal> findByStateIn(List<String> states);
}
