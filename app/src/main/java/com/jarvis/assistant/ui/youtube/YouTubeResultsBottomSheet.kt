package com.jarvis.assistant.ui.youtube

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.jarvis.assistant.JarvisApp
import com.jarvis.assistant.R
import com.jarvis.assistant.automation.YouTubeVideo

class YouTubeResultsBottomSheet : BottomSheetDialogFragment() {

    companion object {
        const val TAG = "YouTubeResultsSheet"
        private const val ARG_QUERY = "arg_query"

        fun newInstance(query: String): YouTubeResultsBottomSheet {
            return YouTubeResultsBottomSheet().apply {
                arguments = Bundle().apply { putString(ARG_QUERY, query) }
            }
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        return inflater.inflate(R.layout.sheet_youtube_results, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val ytManager = JarvisApp.instance.youTubeManager
        val query = arguments?.getString(ARG_QUERY).orEmpty()
        view.findViewById<TextView>(R.id.tvYouTubeHeader).text =
            if (query.isNotBlank()) "YouTube: $query" else "YouTube Search Results"

        val rv = view.findViewById<RecyclerView>(R.id.rvYouTubeVideos)
        rv.layoutManager = LinearLayoutManager(requireContext())
        rv.adapter = VideoAdapter(ytManager.lastSearchResults) { video ->
            ytManager.selectedVideo = video
            ytManager.openVideo(video.videoId)
            dismiss()
        }
    }

    private class VideoAdapter(
        private val videos: List<YouTubeVideo>,
        private val onClick: (YouTubeVideo) -> Unit
    ) : RecyclerView.Adapter<VideoAdapter.VH>() {

        class VH(view: View) : RecyclerView.ViewHolder(view) {
            val tvTitle: TextView = view.findViewById(R.id.tvVideoTitle)
            val tvChannel: TextView = view.findViewById(R.id.tvChannelTitle)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_youtube_video, parent, false)
            return VH(v)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val v = videos[position]
            holder.tvTitle.text = v.title
            holder.tvChannel.text = v.channelTitle
            holder.itemView.setOnClickListener { onClick(v) }
        }

        override fun getItemCount(): Int = videos.size
    }
}
