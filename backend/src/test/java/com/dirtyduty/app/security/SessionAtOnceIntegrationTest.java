package com.dirtyduty.app.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.Session;

/** An app that opens asks for several things at once, all in one session. */
@SpringBootTest
@AutoConfigureMockMvc // the context most integration tests share
class SessionAtOnceIntegrationTest {
  @Autowired private FindByIndexNameSessionRepository<? extends Session> sessions;

  @Test
  void twoRequestsMayAddTheSameThingToTheirSession() {
    addTwice(sessions);
  }

  private static <S extends Session> void addTwice(FindByIndexNameSessionRepository<S> sessions) {
    S created = sessions.createSession();
    sessions.save(created);
    try {
      S one = sessions.findById(created.getId());
      S other = sessions.findById(created.getId());
      one.setAttribute("test.day", "one");
      other.setAttribute("test.day", "other");
      sessions.save(one);
      sessions.save(other);
      String saved = sessions.findById(created.getId()).getAttribute("test.day");
      assertThat(saved).isEqualTo("other");
    } finally {
      sessions.deleteById(created.getId());
    }
  }
}
