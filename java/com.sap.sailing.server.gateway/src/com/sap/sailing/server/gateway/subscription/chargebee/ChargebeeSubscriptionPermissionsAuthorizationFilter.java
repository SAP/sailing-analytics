package com.sap.sailing.server.gateway.subscription.chargebee;

import java.io.IOException;
import java.util.logging.Level;
import java.util.logging.Logger;

import javax.servlet.ServletRequest;
import javax.servlet.ServletResponse;
import javax.servlet.http.HttpServletResponse;

import org.apache.shiro.web.util.WebUtils;
import org.json.simple.JSONObject;
import org.json.simple.JSONValue;

import com.sap.sailing.server.gateway.deserialization.impl.Helpers;
import com.sap.sailing.server.gateway.subscription.SubscriptionPermissionsAuthorizationFilter;

/**
 * Shiro authorization filter for Chargebee webhook handler servlet, implementation of
 * {@code SubscriptionPermissionsAuthorizationFilter}. Use this filter by adding configuration into shiro.ini:<br>
 * <code>
 * subscriptionPermissions = com.sap.sailing.server.gateway.subscription.chargebee.ChargebeeSubscriptionPermissionsAuthorizationFilter
 * /subscription/hooks = bearerToken,subscriptionPermissions
 * </code>
 * 
 * @author Tu Tran
 */
public class ChargebeeSubscriptionPermissionsAuthorizationFilter extends SubscriptionPermissionsAuthorizationFilter {
    private static final Logger logger = Logger
            .getLogger(ChargebeeSubscriptionPermissionsAuthorizationFilter.class.getName());

    @Override
    protected String getSubscriptionUserName(ServletRequest request) {
        try {
            final Object requestBody = JSONValue.parseWithException(request.getReader());
            final JSONObject requestObject = Helpers.toJSONObjectSafe(requestBody);
            logger.info(() -> "Received Chargebee webhook: " + requestObject.toJSONString());
            final SubscriptionWebHookEvent event = new SubscriptionWebHookEvent(requestObject);
            if (!event.isValidEvent()) {
                throw new IllegalArgumentException("Invalid Chargebee webhook event");
            }
            request.setAttribute("event", event);
            return event.getCustomerId();
        } catch (Exception e) {
            logger.log(Level.SEVERE, "Chargebee subscription webhook permission checking error", e);
            return null;
        }
    }

    /**
     * Chargebee can be configured to send webhook events of types that this server does not process, i.e. whose
     * {@code event_type} is not one of the {@link SubscriptionWebHookEventType} literals, so that
     * {@link SubscriptionWebHookEvent#getEventType()} returns {@code null}. If such an event does not carry the
     * customer where {@link SubscriptionWebHookEvent#getCustomerId()} looks for it, {@link #isAccessAllowed} denies
     * the request. Answering with the default 401 or 403 status would make Chargebee consider the delivery failed and
     * keep re-scheduling it, possibly leading to webhook failure notifications or a disabled webhook endpoint.
     * <p>
     * Therefore, if the denied request is an unsupported event from an authenticated caller, this method acknowledges
     * it with status 200 and returns {@code false}, which makes Shiro stop the filter chain. This way the webhook
     * handler is never invoked for the event, so it is guaranteed that the event is not processed even though the
     * response reports success. All other denied requests are handled by the default implementation.
     */
    @Override
    protected boolean onAccessDenied(final ServletRequest request, final ServletResponse response) throws IOException {
        final Object event = request.getAttribute("event");
        final boolean continueFilterChain;
        if (event instanceof SubscriptionWebHookEvent && ((SubscriptionWebHookEvent) event).getEventType() == null
                && getSubject(request, response).isAuthenticated()) {
            logger.info(() -> "Acknowledging unsupported Chargebee webhook event "
                    + ((SubscriptionWebHookEvent) event).getEventId() + " without processing it");
            WebUtils.toHttp(response).setStatus(HttpServletResponse.SC_OK);
            continueFilterChain = false;
        } else {
            continueFilterChain = super.onAccessDenied(request, response);
        }
        return continueFilterChain;
    }
}
