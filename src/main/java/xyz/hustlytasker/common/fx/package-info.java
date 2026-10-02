/**
 * Exchange rates to VND for the currencies a client can be billed in (task Pricing). One source for every module, so
 * no path invents its own default rate again (the old 25300-on-the-server vs 26078-in-the-wizard split).
 */
@org.springframework.modulith.NamedInterface("fx")
package xyz.hustlytasker.common.fx;
