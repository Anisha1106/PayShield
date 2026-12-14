package com.payshield;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import java.math.BigDecimal;
import java.util.*;

@RestController @RequestMapping("/api/admin")
class AdminController {
    private final CustomerRepository customers;private final TransactionRepository txs;private final RiskRuleRepository rules;private final AuditRepository audits;
    AdminController(CustomerRepository c,TransactionRepository t,RiskRuleRepository r,AuditRepository a){customers=c;txs=t;rules=r;audits=a;}
    @GetMapping("/customers") List<Map<String,Object>> customers(){return customers.findAll().stream().map(c->Map.<String,Object>of("id",c.id,"email",c.email,"fullName",c.fullName,"role",c.role.name(),"status",c.status)).toList();}
    @GetMapping("/transactions") List<TxResponse> transactions(){return txs.findTop200ByOrderByCreatedAtDesc().stream().map(TransactionController::dto).toList();}
    @PostMapping("/transactions/{id}/decision") @Transactional TxResponse decide(@PathVariable UUID id,@RequestBody Map<String,String> body,Authentication auth){PaymentTransaction tx=txs.findById(id).orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"Transaction not found"));if(tx.status!=TxStatus.REVIEW)throw new ResponseStatusException(HttpStatus.CONFLICT,"Transaction is not awaiting review");String decision=body.get("decision");if(!Set.of("AUTHORIZE","DECLINE").contains(decision))throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Decision must be AUTHORIZE or DECLINE");tx.status="AUTHORIZE".equals(decision)?TxStatus.AUTHORIZED:TxStatus.DECLINED;tx.processorCode="ADMIN_"+decision;txs.save(tx);audits.save(new AuditLog(UUID.fromString(auth.getName()),"REVIEW_"+decision,tx.id,"Administrator resolved a payment review"));return TransactionController.dto(tx);}
    @GetMapping("/risk-rules") List<Map<String,Object>> riskRules(){return rules.findAll().stream().map(r->Map.<String,Object>of("key",r.ruleKey,"enabled",r.enabled,"threshold",r.threshold,"explanation",r.explanation)).toList();}
    @PutMapping("/risk-rules/{key}") Map<String,Object> updateRule(@PathVariable String key,@RequestBody RuleRequest request){RiskRule r=rules.findById(key).orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"Rule not found"));if(request.threshold()==null||request.threshold().signum()<0||request.explanation()==null||request.explanation().isBlank())throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"A nonnegative threshold and explanation are required");r.enabled=request.enabled();r.threshold=request.threshold();r.explanation=request.explanation();rules.save(r);return Map.of("key",r.ruleKey,"enabled",r.enabled,"threshold",r.threshold,"explanation",r.explanation);}
    @GetMapping("/audit") List<Map<String,Object>> audit(){return audits.findTop200ByOrderByCreatedAtDesc().stream().map(a->Map.<String,Object>of("id",a.id,"actorId",String.valueOf(a.actorId),"action",a.action,"targetId",String.valueOf(a.targetId),"details",a.details,"createdAt",a.createdAt.toString())).toList();}
    @GetMapping("/analytics") Map<String,Object> analytics(){List<PaymentTransaction> all=txs.findAll();Map<String,Long> statuses=new TreeMap<>();all.forEach(t->statuses.merge(t.status.name(),1L,Long::sum));BigDecimal volume=all.stream().filter(t->t.status==TxStatus.CAPTURED).map(t->t.amount).reduce(BigDecimal.ZERO,BigDecimal::add);return Map.of("transactionCount",all.size(),"customerCount",customers.count(),"capturedVolume",volume,"statusCounts",statuses);}
}
