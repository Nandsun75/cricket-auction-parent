package com.cricketauction.functional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import io.restassured.response.Response;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** FEAT-012 AC-5: two concurrent refreshes with the same token (20 runs, default 60 s grace). */
@Tag("FEAT-012")
class FEAT012ConcurrentRefreshFT extends FunctionalTestBase {

    @Test
    @Tag("AC-5")
    void bothConcurrentRefreshesSucceedAndAtLeastOneReturnedTokenKeepsWorking() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int run = 0; run < 20; run++) {
                String n = freshPhone();
                Response registration = registerUser("Ravi", "Kumar", n);
                registration.then().statusCode(201);
                String r1 = registration.path("refreshToken");

                CountDownLatch go = new CountDownLatch(1);
                Callable<Response> task = () -> {
                    go.await();
                    return refresh(r1);
                };
                Future<Response> a = pool.submit(task);
                Future<Response> b = pool.submit(task);
                go.countDown();
                List<Response> responses = new ArrayList<>(List.of(a.get(), b.get()));

                long ok = responses.stream().filter(r -> r.statusCode() == 200).count();
                assertThat(ok).as("run %d: neither may get 401", run).isEqualTo(2);
                String ta = responses.get(0).path("refreshToken");
                String tb = responses.get(1).path("refreshToken");
                assertThat(ta).isNotEqualTo(tb);

                // BR-3(c): only the later rotation's token keeps working; the earlier one gets a plain
                // 401 and revokes nothing (AC-16 rule), so trying both is safe.
                if (refresh(ta).statusCode() != 200) {
                    refresh(tb).then().statusCode(200);
                }
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
