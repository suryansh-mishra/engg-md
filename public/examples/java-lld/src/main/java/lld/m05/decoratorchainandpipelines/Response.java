package lld.m05.decoratorchainandpipelines;

public record Response(int status, String body) {
    public static Response ok(String body) {
        return new Response(200, body);
    }

    public static Response rejected(int status, String reason) {
        return new Response(status, reason);
    }

    public boolean isOk() {
        return status == 200;
    }
}
