package lld.m05.decoratorchainandpipelines;

@FunctionalInterface
public interface Handler {
    Response handle(Request request);
}
