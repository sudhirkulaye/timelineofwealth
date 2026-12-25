package com.timelineofwealth.service.visitors;

import java.time.LocalDateTime;

/** One public page opened by one visitor, or ("seen") the note its browser sends once somebody really uses the page. */
public class Visit {
    public LocalDateTime time;
    public boolean seen;
    public String ip = "";
    /** Two letters from Cloudflare; empty when unknown. */
    public String country = "";
    public String path = "";
    /** Site the visitor came from; empty when unknown or this site. */
    public String source = "";
    /** Browser name; empty when the visitor sent none. */
    public String agent = "";
}
