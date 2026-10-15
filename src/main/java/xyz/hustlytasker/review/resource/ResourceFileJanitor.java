package xyz.hustlytasker.review.resource;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import xyz.hustlytasker.review.storage.R2Storage;
import xyz.hustlytasker.common.scheduling.ScheduledJobLock;
import java.time.Clock;
import java.time.LocalDateTime;

/** Default dry-run. A file row is locked and references are rechecked before any physical deletion. */
@Component
@RequiredArgsConstructor
@Slf4j
public class ResourceFileJanitor {
    private final JdbcTemplate db;
    private final org.springframework.transaction.PlatformTransactionManager transactionManager;
    private final ScheduledJobLock jobs;
    private final R2Storage r2;
    private final Clock clock;
    @Value("${app.review.resource-files.purge-dry-run:true}") private boolean dryRun=true;
    @Scheduled(cron="0 20 4 * * *")
    public void scheduled(){jobs.runExclusive("review.resource-file-orphans",this::sweep);}

    public int sweep() {
        var cutoff=LocalDateTime.now(clock).minusHours(24);
        var ids=db.queryForList("SELECT id FROM \"ResourceFile\" f WHERE \"createdAt\"<? AND \"expiresAt\"<? AND NOT EXISTS (SELECT 1 FROM \"TaskResourceItem\" i WHERE i.\"resourceFileId\"=f.id) ORDER BY \"createdAt\" LIMIT 500",String.class,cutoff,cutoff);
        if(dryRun){if(!ids.isEmpty())log.info("Resource file purge DRY_RUN: {} candidates",ids.size());return ids.size();}
        int removed=0;
        for(String id:ids) try {
            Boolean done=new TransactionTemplate(transactionManager).execute(status->{
                var rows=db.queryForList("SELECT * FROM \"ResourceFile\" WHERE id=? AND \"createdAt\"<? AND \"expiresAt\"<? FOR UPDATE",id,cutoff,cutoff);
                if(rows.isEmpty()||db.queryForObject("SELECT count(*) FROM \"TaskResourceItem\" WHERE \"resourceFileId\"=?",Integer.class,id)>0)return false;
                var row=rows.getFirst();String upload=(String)row.get("uploadId"),stage=(String)row.get("stagingKey");
                if("PENDING".equals(row.get("status"))&&upload!=null&&!R2Storage.SINGLE_PART_UPLOAD_ID.equals(upload))r2.abortMultipartUpload(stage,upload);
                r2.deleteObject((String)row.get("r2Key"));r2.deleteObject(stage);
                db.update("DELETE FROM \"ResourceFile\" WHERE id=?",id);return true;
            });
            if(Boolean.TRUE.equals(done))removed++;
        }catch(RuntimeException e){log.warn("Resource file purge failed for id={} ({})",id,e.getClass().getSimpleName());}
        return removed;
    }
}
