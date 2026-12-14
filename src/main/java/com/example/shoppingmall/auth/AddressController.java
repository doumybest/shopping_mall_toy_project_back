package com.example.shoppingmall.auth;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/addresses")
public class AddressController {
    public record Address(Long id,@NotBlank @Size(max=50) String recipient,
        @NotBlank @Pattern(regexp="[0-9+() -]{8,30}") String phone,
        @NotBlank @Size(min=5,max=300) String address,boolean preferred) {}
    private final JdbcTemplate db;
    private final MemberService members;

    public AddressController(JdbcTemplate db, MemberService members) {
        this.db=db;
        this.members=members;
    }

    private final java.net.http.HttpClient client = java.net.http.HttpClient.newBuilder()
        .connectTimeout(java.time.Duration.ofSeconds(4)).build();

    @GetMapping("/postal/{code:[0-9]{7}}")
    public List<String> lookup(@PathVariable String code) {
        var request = java.net.http.HttpRequest.newBuilder(
            java.net.URI.create("https://zipcloud.ibsnet.co.jp/api/search?zipcode="+code))
            .timeout(java.time.Duration.ofSeconds(6)).build();
        try {
            var response=client.send(request,java.net.http.HttpResponse.BodyHandlers.ofString());
            var data=new tools.jackson.databind.ObjectMapper().readTree(response.body());
            if (response.statusCode()==200 && data.path("status").asInt()==200) {
                var results=new java.util.ArrayList<String>();
                for (var item:data.path("results"))
                    results.add("〒"+code.substring(0,3)+"-"+code.substring(3)+" "+
                        item.path("address1").asString()+item.path("address2").asString()+item.path("address3").asString());
                return results;
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (java.io.IOException | tools.jackson.core.JacksonException ex) {
            // Manual input remains available when the upstream service is unavailable.
        }
        throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,"住所検索を利用できません。手入力してください。");
    }

    @GetMapping
    public List<Address> list(Authentication auth) {
        return db.query("SELECT * FROM mall_addresses WHERE member_id=? ORDER BY preferred DESC,id DESC",
            (r,i)->new Address(r.getLong("id"),r.getString("recipient"),r.getString("phone"),
                r.getString("address"),r.getInt("preferred")==1),members.current(auth).id());
    }

    @PostMapping
    @Transactional
    public void save(Authentication auth,@RequestBody @Valid Address body) {
        long owner=members.current(auth).id();
        members.lockEntity(owner);
        if (body.address().strip().length()<5) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        if (body.preferred()) db.update("UPDATE mall_addresses SET preferred=0 WHERE member_id=?",owner);
        if (body.id()==null) {
            db.update("INSERT INTO mall_addresses(member_id,recipient,phone,address,preferred) VALUES(?,?,?,?,?)",
                owner,body.recipient().strip(),body.phone(),body.address().strip(),body.preferred()?1:0);
        } else {
            check(db.update("UPDATE mall_addresses SET recipient=?,phone=?,address=?,preferred=? WHERE id=? AND member_id=?",
                body.recipient().strip(),body.phone(),body.address().strip(),body.preferred()?1:0,body.id(),owner));
        }
    }

    @DeleteMapping("/{id}")
    @Transactional
    public void remove(Authentication auth,@PathVariable long id) {
        long owner=members.current(auth).id();
        members.lockEntity(owner);
        check(db.update("DELETE FROM mall_addresses WHERE member_id=? AND id=?",owner,id));
    }

    private void check(int count) {
        if (count!=1) throw new ResponseStatusException(HttpStatus.NOT_FOUND,"配送先が見つかりません。");
    }
}
