package in.demo.filing.organisation;

import com.fasterxml.jackson.databind.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class LocalModel {
    static final String VERSION="local-en-v2";
    private final ObjectMapper mapper;
    private final String python;
    private final String script;
    private final Semaphore slots=new Semaphore(2);

    LocalModel(ObjectMapper mapper,@Value("${docket.python:python3}") String python,
               @Value("${docket.worker:../intelligence/worker.py}") String script) {
        this.mapper=mapper;
        this.python=python;
        this.script=script;
    }

    @Value("${docket.ai-enabled:true}")
    boolean enabled=true;

    JsonNode run(Object input) {
        if (!enabled) throw new IllegalStateException("Analysis paused. Use manual review.");
        if (!slots.tryAcquire()) throw new IllegalStateException("Analysis busy. Manual review remains available.");
        Process child=null;
        try {
            var builder=new ProcessBuilder(python,"-I",script).redirectError(ProcessBuilder.Redirect.DISCARD);
            var env=builder.environment();
            env.keySet().removeIf(k->!Set.of("PATH","Path","SYSTEMROOT","SystemRoot","TMPDIR","TMP","TEMP","LANG").contains(k));
            env.put("OMP_THREAD_LIMIT","1");
            env.put("OPENBLAS_NUM_THREADS","1");
            child=builder.start();
            Process process=child;
            FutureTask<JsonNode> task=new FutureTask<>(()->{
                try (var out=process.getOutputStream()) { mapper.writeValue(out,input); }
                try (var in=process.getInputStream()) {
                    byte[] bytes=in.readNBytes(2000001);
                    if (bytes.length>2000000 || process.waitFor()!=0) throw new IOException();
                    return mapper.readTree(bytes);
                }
            });
            Thread.startVirtualThread(task);
            return task.get(45,TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Analysis interrupted");
        } catch (IOException | ExecutionException | TimeoutException e) {
            throw new IllegalStateException("Local analysis unavailable. Check limits and worker setup or review manually.");
        } finally {
            if (child!=null && child.isAlive()) {
                child.descendants().forEach(ProcessHandle::destroyForcibly);
                child.destroyForcibly();
            }
            slots.release();
        }
    }
}
