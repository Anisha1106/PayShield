package com.payshield;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import io.jsonwebtoken.Jwts;
import javax.crypto.SecretKey;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;

record RegisterRequest(@Email @NotBlank String email,@NotBlank @Size(min=10,max=72) String password,@NotBlank @Size(max=120) String fullName){}
record LoginRequest(@Email @NotBlank String email,@NotBlank String password){}
record AuthResponse(String token,String role,String name){}
record PaymentRequest(@NotBlank @Size(max=120) String merchant,@NotNull @DecimalMin("0.01") @Digits(integer=17,fraction=2) BigDecimal amount,@NotBlank @Pattern(regexp="[A-Z]{3}") String currency,@NotBlank String category,@NotBlank String paymentToken,@NotBlank @Size(max=100) String idempotencyKey){}
record TxResponse(UUID id,String merchant,BigDecimal amount,String currency,String status,String processorCode,int riskScore,String riskExplanation,Instant createdAt){}
record ProfileResponse(UUID id,String email,String fullName,String role,String currency,BigDecimal availableBalance){}
record RuleRequest(boolean enabled,BigDecimal threshold,String explanation){}

@RestController @RequestMapping("/api/auth")
class AuthController {
    private final CustomerRepository customers;private final AccountRepository accounts;private final TransactionRepository txs;private final LedgerService ledger;private final PasswordEncoder encoder;private final SecretKey key;private final long expiry;
    AuthController(CustomerRepository c,AccountRepository a,TransactionRepository t,LedgerService l,PasswordEncoder e,SecretKey k,@Value("${app.jwt-expiration-minutes}")long expiry){customers=c;accounts=a;txs=t;ledger=l;encoder=e;key=k;this.expiry=expiry;}
    @PostMapping("/register") @Transactional AuthResponse register(@Valid @RequestBody RegisterRequest r){String email=r.email().toLowerCase(Locale.ROOT);if(customers.findByEmail(email).isPresent())throw new ResponseStatusException(HttpStatus.CONFLICT,"Email already registered");Customer c=customers.save(new Customer(email,encoder.encode(r.password()),r.fullName(),Role.CUSTOMER));Account a=accounts.save(new Account(c.id,"USD"));PaymentTransaction opening=new PaymentTransaction(c.id,a.id,"Synthetic opening balance",new BigDecimal("5000.00"),"USD","OPENING","opening-"+c.id);opening.status=TxStatus.CAPTURED;opening.processorCode="LOCAL_SEED";txs.save(opening);ledger.openingBalance(a.id,opening.id,opening.amount);return token(c);}
    @PostMapping("/login") AuthResponse login(@Valid @RequestBody LoginRequest r){Customer c=customers.findByEmail(r.email().toLowerCase(Locale.ROOT)).filter(x->encoder.matches(r.password(),x.passwordHash)).orElseThrow(()->new ResponseStatusException(HttpStatus.UNAUTHORIZED,"Invalid email or password"));if(!"ACTIVE".equals(c.status))throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Account is not active");return token(c);}
    private AuthResponse token(Customer c){String t=Jwts.builder().subject(c.id.toString()).claim("role",c.role.name()).issuedAt(new Date()).expiration(Date.from(Instant.now().plus(expiry,java.time.temporal.ChronoUnit.MINUTES))).signWith(key).compact();return new AuthResponse(t,c.role.name(),c.fullName);}
}

@RestController @RequestMapping("/api")
class CustomerController {
    private final CustomerRepository customers;private final AccountRepository accounts;private final LedgerService ledger;private final TransactionRepository txs;
    CustomerController(CustomerRepository c,AccountRepository a,LedgerService l,TransactionRepository t){customers=c;accounts=a;ledger=l;txs=t;}
    @GetMapping("/profile") ProfileResponse profile(Authentication auth){UUID id=id(auth);Customer c=customers.findById(id).orElseThrow();Account a=accounts.findByCustomerId(id).orElseThrow();return new ProfileResponse(c.id,c.email,c.fullName,c.role.name(),a.currency,balance(a.id));}
    @PutMapping("/profile") ProfileResponse update(Authentication auth,@RequestBody Map<String,String> body){String name=body.get("fullName");if(name==null||name.isBlank()||name.length()>120)throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"fullName is required");Customer c=customers.findById(id(auth)).orElseThrow();c.fullName=name.trim();customers.save(c);return profile(auth);}
    @GetMapping("/account") ProfileResponse account(Authentication auth){return profile(auth);}
    @GetMapping("/transactions") List<TxResponse> history(Authentication auth){return txs.findTop50ByCustomerIdOrderByCreatedAtDesc(id(auth)).stream().map(TransactionController::dto).toList();}
    private BigDecimal balance(UUID account){return ledger.availableBalance(account);}
    static UUID id(Authentication a){return UUID.fromString(a.getName());}
}

@RestController @RequestMapping("/api/payments")
class TransactionController {
    private final CustomerRepository customers;private final AccountRepository accounts;private final TransactionRepository txs;private final LedgerService ledger;private final RiskEvaluationService riskEngine;private final PaymentProcessor processor;private final AuditRepository audits;
    TransactionController(CustomerRepository c,AccountRepository a,TransactionRepository t,LedgerService l,RiskEvaluationService riskEngine,PaymentProcessor p,AuditRepository audits){customers=c;accounts=a;txs=t;ledger=l;this.riskEngine=riskEngine;processor=p;this.audits=audits;}
    @PostMapping @Transactional TxResponse pay(Authentication auth,@Valid @RequestBody PaymentRequest r){UUID owner=CustomerController.id(auth);var existing=txs.findByCustomerIdAndIdempotencyKey(owner,r.idempotencyKey());if(existing.isPresent())return dto(existing.get());Account account=accounts.findByCustomerId(owner).orElseThrow();if(!account.status.equals("ACTIVE"))throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Account is not active");if(!account.currency.equals(r.currency()))throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Currency does not match account");
      RiskAssessment assessment=riskEngine.evaluate(owner,r.amount(),r.category());int score=assessment.score();List<String> flags=assessment.explanations();
      PaymentTransaction tx=new PaymentTransaction(owner,account.id,r.merchant().trim(),r.amount(),r.currency(),r.category().toUpperCase(Locale.ROOT),r.idempotencyKey());tx.riskScore=score;tx.riskExplanation=String.join("; ",flags);if(score>=70){tx.status=TxStatus.REVIEW;tx.processorCode="RISK_REVIEW";}else{ProcessorDecision result=processor.authorize(r.paymentToken());tx.processorCode=result.code();tx.status=result.review()?TxStatus.REVIEW:(result.approved()?(score>=40?TxStatus.REVIEW:TxStatus.AUTHORIZED):TxStatus.DECLINED);}
      PaymentTransaction saved=txs.save(tx);audits.save(new AuditLog(owner,"PAYMENT_"+saved.status,saved.id,"Payment authorization processed"));return dto(saved);}
    @PostMapping("/{id}/capture") @Transactional TxResponse capture(Authentication auth,@PathVariable UUID id){PaymentTransaction tx=ownedForUpdate(auth,id);accounts.findByCustomerIdForUpdate(tx.customerId).orElseThrow();if(tx.status!=TxStatus.AUTHORIZED)throw new ResponseStatusException(HttpStatus.CONFLICT,"Only authorized payments can be captured");BigDecimal available=ledger.availableBalance(tx.accountId);if(available.compareTo(tx.amount)<0)throw new ResponseStatusException(HttpStatus.CONFLICT,"Insufficient available balance");tx.status=TxStatus.CAPTURED;txs.save(tx);ledger.capture(tx.accountId,tx.id,tx.amount);audits.save(new AuditLog(CustomerController.id(auth),"PAYMENT_CAPTURED",tx.id,"Payment captured"));return dto(tx);}
    @PostMapping("/{id}/reverse") @Transactional TxResponse reverse(Authentication auth,@PathVariable UUID id){PaymentTransaction tx=ownedForUpdate(auth,id);if(tx.status==TxStatus.CAPTURED)accounts.findByCustomerIdForUpdate(tx.customerId).orElseThrow();if(tx.status!=TxStatus.AUTHORIZED&&tx.status!=TxStatus.CAPTURED)throw new ResponseStatusException(HttpStatus.CONFLICT,"Only authorized or captured payments can be reversed");if(tx.status==TxStatus.CAPTURED){ledger.reverse(tx.accountId,tx.id,tx.amount);}tx.status=TxStatus.REVERSED;txs.save(tx);audits.save(new AuditLog(CustomerController.id(auth),"PAYMENT_REVERSED",tx.id,"Payment reversed"));return dto(tx);}
    private PaymentTransaction ownedForUpdate(Authentication a,UUID id){return txs.findByIdForUpdate(id).filter(t->t.customerId.equals(CustomerController.id(a))).orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND));}
    static TxResponse dto(PaymentTransaction t){return new TxResponse(t.id,t.merchant,t.amount,t.currency,t.status.name(),t.processorCode,t.riskScore,t.riskExplanation,t.createdAt);}
}
