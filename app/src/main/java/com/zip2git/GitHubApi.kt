package com.zip2git

import android.util.Base64
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

data class Repo(val owner: String, val name: String, val branch: String, val private: Boolean) {
    val fullName get() = "$owner/$name"
}

class GitHubApi(private val token: String) {
    private val client = OkHttpClient.Builder().callTimeout(180, TimeUnit.SECONDS).build()
    private val json = "application/json".toMediaType()

    private fun raw(method: String, path: String, body: JSONObject? = null): String {
        val rb = if (method == "GET") null else (body ?: JSONObject()).toString().toRequestBody(json)
        val req = Request.Builder()
            .url("https://api.github.com$path")
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/vnd.github+json")
            .method(method, rb).build()
        client.newCall(req).execute().use { r ->
            val t = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw IOException("GitHub ${r.code}: $t")
            return t
        }
    }

    private fun call(method: String, path: String, body: JSONObject? = null): JSONObject {
        val t = raw(method, path, body)
        return if (t.isBlank()) JSONObject() else JSONObject(t)
    }

    private fun toRepo(o: JSONObject) = Repo(
        o.getJSONObject("owner").getString("login"), o.getString("name"),
        o.optString("default_branch", "main"), o.optBoolean("private")
    )

    fun login(): String = call("GET", "/user").getString("login")

    /** Repos the user can push to, most recently pushed first (up to 300). */
    fun listRepos(): List<Repo> {
        val out = mutableListOf<Repo>()
        for (page in 1..3) {
            val arr = JSONArray(raw("GET", "/user/repos?per_page=100&page=$page&sort=pushed" +
                "&affiliation=owner,collaborator,organization_member"))
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                if (o.optJSONObject("permissions")?.optBoolean("push", true) != false) out.add(toRepo(o))
            }
            if (arr.length() < 100) break
        }
        return out
    }

    fun createRepo(name: String, private: Boolean): Repo =
        toRepo(call("POST", "/user/repos", JSONObject()
            .put("name", name).put("private", private).put("auto_init", true)))

    private fun blob(owner: String, repo: String, bytes: ByteArray): String =
        call("POST", "/repos/$owner/$repo/git/blobs", JSONObject()
            .put("content", Base64.encodeToString(bytes, Base64.NO_WRAP))
            .put("encoding", "base64")).getString("sha")

    /**
     * Pushes files as ONE commit on [branch].
     * replaceAll=false: add/overwrite files, keep everything else in the repo.
     * replaceAll=true : repo ends up identical to the ZIP (other files are deleted).
     * Returns the number of files whose content was uploaded.
     */
    fun push(r: Repo, branch: String, files: List<Pair<String, ByteArray>>, message: String,
             replaceAll: Boolean, onProgress: (Int, Int) -> Unit) {
        val parent = call("GET", "/repos/${r.owner}/${r.name}/git/ref/heads/$branch")
            .getJSONObject("object").getString("sha")
        val tree = JSONArray()
        files.forEachIndexed { i, (path, data) ->
            onProgress(i + 1, files.size)
            tree.put(JSONObject().put("path", path).put("mode", "100644")
                .put("type", "blob").put("sha", blob(r.owner, r.name, data)))
        }
        val treeBody = JSONObject().put("tree", tree)
        if (!replaceAll) {
            val baseTree = call("GET", "/repos/${r.owner}/${r.name}/git/commits/$parent")
                .getJSONObject("tree").getString("sha")
            treeBody.put("base_tree", baseTree)
        }
        val treeSha = call("POST", "/repos/${r.owner}/${r.name}/git/trees", treeBody).getString("sha")
        val commit = call("POST", "/repos/${r.owner}/${r.name}/git/commits", JSONObject()
            .put("message", message).put("tree", treeSha)
            .put("parents", JSONArray().put(parent))).getString("sha")
        call("PATCH", "/repos/${r.owner}/${r.name}/git/refs/heads/$branch",
            JSONObject().put("sha", commit).put("force", false))
    }
}
