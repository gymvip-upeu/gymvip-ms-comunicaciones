package com.gymvip.comms.infrastructure;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class ResendSenderConfigurationTest {
 @Test void aKeyDoesNotMakeAnExampleSenderReadyForProduction(){
  for(String sender:new String[]{"avisos@avisos.TU-DOMINIO.com","sender@example.com","sender@fixture.invalid","sender@localhost.test"})
   assertFalse(new ResendEmailSender("re_synthetic_key",sender).isConfigured(),sender);
 }
 @Test void validSenderFormatAndResendTrialAreOnlyConfigurationNotDelivery(){
  assertTrue(new ResendEmailSender("re_synthetic_key","onboarding@resend.dev").isConfigured());
  assertTrue(new ResendEmailSender("re_synthetic_key","GYM VIP <avisos@notification-fixture.org>").isConfigured());
  assertFalse(new ResendEmailSender("","onboarding@resend.dev").isConfigured());
  assertFalse(new ResendEmailSender("re_synthetic_key",null).isConfigured());
 }
 @Test void malformedSenderAndHeaderInjectionAreRejected(){
  for(String sender:new String[]{"correo-sin-arroba","sender@domain.org\r\nBcc: other@domain.org","sender@gmail.com"})
   assertFalse(new ResendEmailSender("re_synthetic_key",sender).isConfigured());
 }
}
